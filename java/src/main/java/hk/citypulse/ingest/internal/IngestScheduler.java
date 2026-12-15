package hk.citypulse.ingest.internal;

import hk.citypulse.ingest.internal.Model.ClaimedTask;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * 调度循环（P01 §2.3）：每个 tick 依次 回收过期租约 → 续租 → 探针 → 生成任务 → 派发 → 每晚补齐（到点时，在后台执行）。
 * 只在 {@code citypulse.ingest.enabled=true} 时启动；第一次 tick 在启动后立即执行，
 * 所以重启后当前格子马上就有任务（RV03 §3 补充 1）。执行在虚拟线程上，并发不超过 concurrency。
 */
@Component
@ConditionalOnProperty(name = "citypulse.ingest.enabled", havingValue = "true")
class IngestScheduler implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(IngestScheduler.class);

    private final TaskGenerator generator;
    private final TaskExecutor executor;
    private final TaskRepository repo;
    private final HealthProbe probe;
    private final InFlight inFlight;
    private final NightlyArchive nightly;
    private final IngestProperties props;
    private final AtomicBoolean nightlyRunning = new AtomicBoolean();

    private ScheduledExecutorService loop;
    private ExecutorService workers;
    private Instant lastRenew = Instant.EPOCH;
    private volatile boolean running;

    IngestScheduler(TaskGenerator generator, TaskExecutor executor, TaskRepository repo, HealthProbe probe,
                    InFlight inFlight, NightlyArchive nightly, IngestProperties props) {
        this.generator = generator;
        this.executor = executor;
        this.repo = repo;
        this.probe = probe;
        this.inFlight = inFlight;
        this.nightly = nightly;
        this.props = props;
    }

    @Override
    public void start() {
        workers = Executors.newVirtualThreadPerTaskExecutor();
        loop = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("ingest-loop").daemon().factory());
        loop.scheduleWithFixedDelay(this::tick, 0, props.tick().toMillis(), TimeUnit.MILLISECONDS);
        running = true;
        log.info("Ingest scheduler started (tick {}, concurrency {})", props.tick(), props.concurrency());
    }

    @Override
    public void stop() {
        running = false;
        loop.shutdownNow();
        workers.shutdown();
        try {
            if (!workers.awaitTermination(30, TimeUnit.SECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    void tick() {
        Instant now = Instant.now();
        step("reap", () -> {
            int n = repo.reap(now);
            if (n > 0) {
                log.warn("Reaped {} task(s) with expired lease", n);
            }
        });
        step("renew", () -> renew(now));
        step("probe", () -> probe.probeDue(now));
        step("generate", () -> generator.tick(now));
        step("dispatch", () -> {
            int free = props.concurrency() - inFlight.snapshot().size();
            List<ClaimedTask> tasks = executor.claim(now, free, null);
            for (ClaimedTask t : tasks) {
                workers.submit(() -> executor.execute(t, Instant.now()));
            }
        });
        step("nightly", () -> {
            // 补数不占 live 的执行槽（D02 §9.4），在单独的虚拟线程上跑
            if (nightly.due(now) && nightlyRunning.compareAndSet(false, true)) {
                workers.submit(() -> {
                    try {
                        nightly.run(Instant.now());
                    } catch (RuntimeException e) {
                        log.error("Nightly archive failed", e);
                    } finally {
                        nightlyRunning.set(false);
                    }
                });
            }
        });
    }

    private void renew(Instant now) {
        if (now.isBefore(lastRenew.plus(props.leaseRenew()))) {
            return;
        }
        lastRenew = now;
        for (Map.Entry<UUID, UUID> e : inFlight.snapshot().entrySet()) {
            repo.renewLease(e.getKey(), e.getValue(), now.plus(props.leaseLive()));
        }
    }

    private static void step(String name, Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            log.error("Ingest {} step failed", name, e);
        }
    }
}
