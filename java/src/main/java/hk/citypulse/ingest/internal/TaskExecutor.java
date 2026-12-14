package hk.citypulse.ingest.internal;

import hk.citypulse.catalog.api.CatalogQuery;
import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.catalog.api.SourceConfig;
import hk.citypulse.ingest.internal.Model.ClaimedTask;
import hk.citypulse.ingest.internal.Model.Completion;
import hk.citypulse.ingest.internal.Model.LogRow;
import hk.citypulse.ingest.internal.Model.Outcome;
import hk.citypulse.ingest.internal.Model.Watermark;
import hk.citypulse.ingest.internal.support.Backoff;
import hk.citypulse.ingest.internal.support.ContentCheck;
import hk.citypulse.ingest.internal.support.ContentSniffer;
import hk.citypulse.ingest.internal.support.FetchResult;
import hk.citypulse.ingest.internal.support.ResultClassifier;
import hk.citypulse.ingest.internal.support.SourceLimiter;
import hk.citypulse.ingest.internal.support.StopCondition;
import hk.citypulse.rawstore.api.LandingOutcome;
import hk.citypulse.rawstore.api.LandingRequest;
import hk.citypulse.rawstore.api.LandingResult;
import hk.citypulse.rawstore.api.QuarantineRequest;
import hk.citypulse.rawstore.api.RawMode;
import hk.citypulse.rawstore.api.RawStore;
import hk.citypulse.rawstore.api.VersionKey;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 执行一次抓取（P01 §2.8.2）：Tx1 领取 → 事务外限速 + HTTP + 校验 → Tx2 原始层 → Tx3 收尾。
 * 这个类的方法<b>不加</b> {@code @Transactional}：HTTP 和限速等待期间不占数据库连接。
 */
@Component
class TaskExecutor {

    private static final Logger log = LoggerFactory.getLogger(TaskExecutor.class);

    private final TaskRepository repo;
    private final CatalogQuery catalog;
    private final RawStore raw;
    private final HttpFetcher http;
    private final SourceLimiter limiter;
    private final InFlight inFlight;
    private final IngestProperties props;
    private final TransactionTemplate tx;

    TaskExecutor(TaskRepository repo, CatalogQuery catalog, RawStore raw, HttpFetcher http, SourceLimiter limiter,
                 InFlight inFlight, IngestProperties props, PlatformTransactionManager txManager) {
        this.repo = repo;
        this.catalog = catalog;
        this.raw = raw;
        this.http = http;
        this.limiter = limiter;
        this.inFlight = inFlight;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    /** Tx1：领取到期任务。{@code resourceId} 为 null 表示不限资源。 */
    List<ClaimedTask> claim(Instant now, int limit, String resourceId) {
        if (limit <= 0) {
            return List.of();
        }
        List<ClaimedTask> tasks = tx.execute(s -> repo.claim(now, limit, resourceId, props.leaseLive()));
        tasks.forEach(t -> inFlight.add(t.taskId(), t.leaseToken()));
        return tasks;
    }

    /** 同步领取并执行（测试和手动排查用）；返回执行的任务数。 */
    int runDue(Instant now, String resourceId) {
        List<ClaimedTask> tasks = claim(now, props.concurrency(), resourceId);
        tasks.forEach(t -> execute(t, now));
        return tasks.size();
    }

    void execute(ClaimedTask task, Instant now) {
        try {
            doExecute(task, now);
        } catch (RuntimeException e) {
            // 收尾本身失败（如数据库断开）：不改状态，等租约过期后由 LeaseReaper 回收
            log.error("Task {} of {} failed unexpectedly", task.taskId(), task.resourceId(), e);
        } finally {
            inFlight.remove(task.taskId());
        }
    }

    private void doExecute(ClaimedTask task, Instant now) {
        Optional<ResourceConfig> resource = catalog.resource(task.resourceId());
        if (resource.isEmpty() || !Recovery.fetchable(resource.get())) {
            finish(task, TaskStatus.SUPERSEDED, null, "RESOURCE_RETIRED", null, null);
            return;
        }
        ResourceConfig r = resource.get();
        if (preflight(task, r, now)) {
            return;
        }
        Watermark wm = repo.watermark(task.versionKey()).orElse(Watermark.EMPTY);
        long started = System.nanoTime();
        Outcome o = fetch(task, r, wm, now);
        int durationMs = (int) Duration.ofNanos(System.nanoTime() - started).toMillis();
        complete(task, r, o, now, durationMs);
    }

    /** 不用联网就能决定的情况；处理了返回 true。 */
    private boolean preflight(ClaimedTask task, ResourceConfig r, Instant now) {
        if (repo.downSources().contains(task.sourceId())) {
            finish(task, TaskStatus.BLOCKED, "SOURCE", "SOURCE_DOWN", null, null);
            return true;
        }
        if (repo.pausedResources().containsKey(task.resourceId())) {
            finish(task, TaskStatus.BLOCKED, "RESOURCE", "RESOURCE_PAUSED", null, null);
            return true;
        }
        if (task.deadlineAt() != null && !now.isBefore(task.deadlineAt())) {
            finish(task, TaskStatus.SUPERSEDED, null, "DEADLINE", null, null);
            return true;
        }
        if (!task.manual() && r.schedule().stopAfterNewContentDaily()) {
            Instant last = repo.watermark(task.versionKey()).map(Watermark::lastLiveNewContentAt).orElse(null);
            if (StopCondition.satisfiedToday(last, now, r.schedule().zone())) {
                finish(task, TaskStatus.SKIPPED, null, "STOP_CONDITION", null, null);
                return true;
            }
        }
        return false;
    }

    private void finish(ClaimedTask task, TaskStatus status, String scope, String result, String error, Instant next) {
        tx.executeWithoutResult(s ->
                repo.complete(new Completion(task.taskId(), task.leaseToken(), status, scope, result, error, next)));
    }

    // ---------------------------------------------------------------- 事务外 + Tx2

    private Outcome fetch(ClaimedTask task, ResourceConfig r, Watermark wm, Instant now) {
        SourceConfig source = catalog.source(r.sourceId()).orElseThrow();
        String ua = source.userAgent() != null ? source.userAgent() : props.userAgent();
        Map<String, String> conditional = new LinkedHashMap<>();
        if (wm.etag() != null) {
            conditional.put("If-None-Match", wm.etag());
        }
        if (wm.lastModified() != null) {
            conditional.put("If-Modified-Since", wm.lastModified());
        }
        HttpFetcher.Response resp;
        try (SourceLimiter.Permit p = limiter.acquire(source.id(), source.rps(), source.concurrency())) {
            resp = http.get(URI.create(r.url()), ua, conditional);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Outcome.failure(FetchResult.TRANSIENT_ERROR, null, "interrupted", null);
        } catch (Exception e) {
            return Outcome.failure(ResultClassifier.ofException(e), null, e.toString(), null);
        }
        return handle(task, r, resp, now);
    }

    private Outcome handle(ClaimedTask task, ResourceConfig r, HttpFetcher.Response resp, Instant now) {
        int status = resp.status();
        VersionKey key = task.versionKey();
        String etag = resp.header("ETag");
        String lm = resp.header("Last-Modified");
        if (status == 304) {
            raw.recordSighting(key, now, RawMode.LIVE);
            return new Outcome(FetchResult.UNCHANGED, 304, null, 0, null, null, etag, lm, null, null, now);
        }
        if (status < 200 || status >= 300) {
            Duration retryAfter = status == 429 || status == 503 ? retryAfter(resp.header("Retry-After")) : null;
            return Outcome.failure(ResultClassifier.ofStatus(status), status, "HTTP " + status, retryAfter);
        }
        byte[] body = resp.body();
        String sniffed = ContentSniffer.sniff(body);
        Optional<String> problem = ContentCheck.check(body, sniffed, r.format(), r.validators());
        if (problem.isPresent()) {
            raw.quarantine(new QuarantineRequest(r.id(), r.datasetId(), problem.get(), sniffed, body, now,
                    r.url(), status));
            return new Outcome(FetchResult.CONTENT_MISMATCH, status, null, body.length, null, problem.get(),
                    null, null, null, null, now);
        }
        LandingResult landed = raw.land(new LandingRequest(key, r.datasetId(), r.format(), RawMode.LIVE, body, null,
                now, parseHttpDate(lm), r.url(), resp.finalUri().toString(), status, headers(resp), sniffed,
                catalog.configHash()));
        FetchResult result = landed.outcome() == LandingOutcome.CONFLICT ? FetchResult.CONFLICT
                : landed.outcome().newContent() ? FetchResult.NEW_CONTENT : FetchResult.UNCHANGED;
        return new Outcome(result, status, landed.outcome().name(), body.length, landed.fileId(), null,
                etag, lm, landed.sha256(), null, now);
    }

    // ---------------------------------------------------------------- Tx3

    private void complete(ClaimedTask task, ResourceConfig r, Outcome o, Instant now, int durationMs) {
        tx.executeWithoutResult(s -> {
            Decision d = decide(task, r, o, now);
            boolean owned = repo.complete(new Completion(task.taskId(), task.leaseToken(), d.status(), d.scope(),
                    o.result().name(), o.error(), d.next()));
            repo.insertLog(new LogRow(task.taskId(), task.resourceId(), task.sourceId(), task.attempts(), now,
                    durationMs, o.httpStatus(), o.result().name(), o.landingOutcome(), o.bytes(), o.fileId(),
                    o.error(), !owned));
            if (!owned) {
                log.warn("Task {} lease was lost; result {} logged only", task.taskId(), o.result());
                return;
            }
            sideEffects(task, r, o, now);
        });
        log.info("{} → {} ({}{} ms)", task.resourceId(), o.result(),
                o.landingOutcome() == null ? "" : o.landingOutcome() + ", ", durationMs);
    }

    private record Decision(TaskStatus status, String scope, Instant next) {
    }

    private Decision decide(ClaimedTask task, ResourceConfig r, Outcome o, Instant now) {
        return switch (o.result()) {
            case NEW_CONTENT -> new Decision(TaskStatus.SUCCEEDED, null, null);
            case UNCHANGED -> new Decision(TaskStatus.UNCHANGED, null, null);
            case CONFLICT -> new Decision(TaskStatus.CONFLICT, null, null);
            case CONTENT_MISMATCH -> new Decision(TaskStatus.QUARANTINED, null, null);
            case REQUEST_REJECTED -> new Decision(TaskStatus.DEAD, null, null);
            case RESOURCE_GONE, ACCESS_DENIED -> new Decision(TaskStatus.BLOCKED, "RESOURCE", null);
            case CONFIG_ERROR -> new Decision(TaskStatus.BLOCKED, "SOURCE", null);
            case TRANSIENT_ERROR -> retry(task, o, now);
        };
    }

    private Decision retry(ClaimedTask task, Outcome o, Instant now) {
        if (task.attempts() > props.maxRetries()) {
            return new Decision(TaskStatus.DEAD, null, null);
        }
        Duration delay = o.retryAfter() != null ? o.retryAfter()
                : Backoff.delay(task.attempts() - 1, props.retryBase(), props.retryMax(),
                ThreadLocalRandom.current().nextDouble());
        Instant next = now.plus(delay);
        if (task.deadlineAt() != null && !next.isBefore(task.deadlineAt())) {
            return new Decision(TaskStatus.SUPERSEDED, null, null);
        }
        return new Decision(TaskStatus.FAILED, null, next);
    }

    /** 水位线（P01 §2.8.3）、源站健康（§2.8.5）、资源级暂停。 */
    private void sideEffects(ClaimedTask task, ResourceConfig r, Outcome o, Instant now) {
        VersionKey key = task.versionKey();
        switch (o.result()) {
            case NEW_CONTENT -> {
                repo.watermarkNewContent(key, o.etag(), o.lastModified(), o.changeHash(), now);
                repo.healthReset(task.sourceId(), now);
            }
            case UNCHANGED -> {
                repo.watermarkUnchanged(key, o.etag(), o.lastModified(), now);
                repo.healthReset(task.sourceId(), now);
            }
            case TRANSIENT_ERROR -> {
                boolean down = repo.healthFailure(task.sourceId(), props.failureThreshold(), o.error(), now);
                if (down) {
                    // 刚刚熔断：本任务改为 blocked(SOURCE)，等探针恢复（D02 §6.5）
                    repo.blockAfterBreak(task.taskId());
                }
            }
            case CONFIG_ERROR -> repo.healthDown(task.sourceId(), o.error(), now);
            case RESOURCE_GONE, ACCESS_DENIED -> repo.pause(task.resourceId(), o.result() + ": " + o.error(),
                    Model.configKey(r), now);
            default -> {
                // CONFLICT、CONTENT_MISMATCH、REQUEST_REJECTED：不改水位线，不计入源站健康
            }
        }
    }

    // ---------------------------------------------------------------- 工具

    private static Map<String, String> headers(HttpFetcher.Response resp) {
        Map<String, String> h = new LinkedHashMap<>();
        for (String name : List.of("Content-Type", "Content-Length", "ETag", "Last-Modified", "Date")) {
            String v = resp.header(name);
            if (v != null) {
                h.put(name.toLowerCase(java.util.Locale.ROOT), v);
            }
        }
        return h;
    }

    static Duration retryAfter(String value) {
        if (value == null) {
            return null;
        }
        try {
            long seconds = Long.parseLong(value.trim());
            return seconds >= 0 ? Duration.ofSeconds(Math.min(seconds, 3600)) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Instant parseHttpDate(String value) {
        if (value == null) {
            return null;
        }
        try {
            return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
