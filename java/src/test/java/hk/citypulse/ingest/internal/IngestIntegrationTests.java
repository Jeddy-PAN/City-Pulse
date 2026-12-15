package hk.citypulse.ingest.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import hk.citypulse.TestcontainersConfiguration;
import hk.citypulse.catalog.api.CatalogQuery;
import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.ingest.api.BackfillReport;
import hk.citypulse.ingest.api.IngestFacade;
import hk.citypulse.ingest.internal.Model.ClaimedTask;
import hk.citypulse.ingest.internal.Model.Completion;
import hk.citypulse.ingest.internal.Model.NewTask;
import java.io.IOException;
import java.io.OutputStream;
import java.io.ByteArrayOutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;

/**
 * 采集层端到端（P01 §2.5）：临时注册表 + 本机 JDK HttpServer 模拟源站 + Testcontainers 数据库。
 * 调度循环不启动（ingest.enabled=false），测试显式调用生成、执行、探针，时间由参数给定。
 */
@SpringBootTest(properties = {
        "citypulse.rawstore.local-fs.root=target/test-ingest-raw",
        "citypulse.ingest.enabled=false",
        "citypulse.ingest.failure-threshold=3"})
@Import(TestcontainersConfiguration.class)
@EnabledIf("dockerAvailable")
class IngestIntegrationTests {

    static boolean dockerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable();
    }

    record Resp(int status, Map<String, String> headers, byte[] body) {
    }

    static final Map<String, Function<HttpExchange, Resp>> ROUTES = new ConcurrentHashMap<>();
    static final Map<String, List<String>> IF_NONE_MATCH = new ConcurrentHashMap<>();
    static final Map<String, AtomicInteger> HITS = new ConcurrentHashMap<>();
    static final HttpServer SERVER;
    static final Path CATALOG;

    static {
        try {
            SERVER = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            SERVER.createContext("/", IngestIntegrationTests::serve);
            SERVER.start();
            CATALOG = Files.createTempDirectory("citypulse-ingest-catalog");
            writeCatalog(CATALOG, SERVER.getAddress().getPort());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void catalogRoot(DynamicPropertyRegistry registry) {
        registry.add("citypulse.catalog.root", CATALOG::toString);
        registry.add("citypulse.ingest.archive-base-url",
                () -> "http://localhost:" + SERVER.getAddress().getPort() + "/archive");
    }

    @AfterAll
    static void stopServer() {
        SERVER.stop(0);
    }

    @Autowired
    TaskGenerator generator;

    @Autowired
    TaskExecutor executor;

    @Autowired
    TaskRepository repo;

    @Autowired
    HealthProbe probe;

    @Autowired
    IngestFacade facade;

    @Autowired
    CatalogQuery catalog;

    @Autowired
    JdbcClient jdbc;

    static final Instant T0 = Instant.parse("2027-01-04T02:00:05Z");    // 10:00:05 HKT，周一
    static final Duration TEN = Duration.ofMinutes(10);

    // ---------------------------------------------------------------- 生成与条件请求

    @Test
    void sameSlotGeneratesOnce() {
        Predicate<ResourceConfig> only = only("test.ingest.slots");

        assertThat(generator.tick(T0, only)).isEqualTo(1);
        assertThat(generator.tick(T0.plusSeconds(5), only)).isZero();
        assertThat(generator.tick(T0.plus(TEN), only)).isEqualTo(1);
    }

    @Test
    void newContentThen304() {
        String id = "test.ingest.etag";
        ROUTES.put("/etag.csv", ex -> "\"v1\"".equals(ex.getRequestHeaders().getFirst("If-None-Match"))
                ? new Resp(304, Map.of("ETag", "\"v1\""), new byte[0]) : csv("\"v1\""));

        generate(id, T0);
        assertThat(executor.runDue(T0, id)).isEqualTo(1);
        assertThat(latestStatus(id)).isEqualTo("succeeded");
        assertThat(etag(id)).isEqualTo("\"v1\"");

        generate(id, T0.plus(TEN));
        executor.runDue(T0.plus(TEN), id);
        assertThat(latestStatus(id)).isEqualTo("unchanged");
        assertThat(IF_NONE_MATCH.get("/etag.csv")).containsExactly(null, "\"v1\"");
        assertThat(count("select count(*) from ops.fetch_log where resource_id = ?", id)).isEqualTo(2);
    }

    /** RV03 #2.3：隔离的内容带了 ETag，水位线也不能改，否则下次 304 卡在错误状态。 */
    @Test
    void quarantineKeepsPreviousEtag() {
        String id = "test.ingest.html";
        AtomicInteger n = new AtomicInteger();
        ROUTES.put("/html.csv", ex -> switch (n.incrementAndGet()) {
            case 1 -> csv("\"v1\"");
            case 2 -> new Resp(200, Map.of("ETag", "\"maintenance\""),
                    "<!DOCTYPE html><html>maintenance</html>".getBytes(StandardCharsets.UTF_8));
            default -> new Resp(304, Map.of(), new byte[0]);
        });

        for (int i = 0; i < 3; i++) {
            Instant t = T0.plus(TEN.multipliedBy(i));
            generate(id, t);
            executor.runDue(t, id);
        }

        assertThat(statuses(id)).containsExactly("succeeded", "quarantined", "unchanged");
        assertThat(etag(id)).isEqualTo("\"v1\"");
        assertThat(IF_NONE_MATCH.get("/html.csv")).containsExactly(null, "\"v1\"", "\"v1\"");
        assertThat(count("select count(*) from raw.quarantine where resource_id = ?", id)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 停止条件

    @Test
    void stopAfterNewContentDaily() {
        String id = "test.ingest.daily";
        ROUTES.put("/daily.csv", ex -> csv(null));
        Instant d1 = Instant.parse("2027-01-04T01:30:10Z");    // 09:30:10 HKT
        Instant d2 = Instant.parse("2027-01-05T01:30:10Z");

        generate(id, d1);
        executor.runDue(d1, id);
        generate(id, d1.plus(Duration.ofHours(1)));
        executor.runDue(d1.plus(Duration.ofHours(1)), id);
        generate(id, d2);
        executor.runDue(d2, id);

        assertThat(statuses(id)).containsExactly("succeeded", "skipped", "unchanged");
        assertThat(HITS.get("/daily.csv").get()).isEqualTo(2);
    }

    // ---------------------------------------------------------------- 熔断与恢复

    @Test
    void transientErrorsBreakSourceAndProbeRecovers() {
        String id = "test.ingest.flaky";
        ROUTES.put("/flaky.csv", ex -> new Resp(503, Map.of(), new byte[0]));
        Instant base = now();
        UUID task = facade.runNow(id);

        for (int i = 1; i <= 3; i++) {
            executor.runDue(base.plus(Duration.ofHours(i)), id);
        }
        assertThat(status(task)).isEqualTo("blocked");
        assertThat(scope(task)).isEqualTo("SOURCE");
        assertThat(health("stub_flaky")).isEqualTo("down");
        assertThat(generator.tick(base.plus(Duration.ofHours(4)), only(id))).isZero();

        // 探针收到 405（不支持 HEAD）也算源站活着（RV03 #3.2）
        assertThat(probe.probe("stub_flaky", base.plus(Duration.ofHours(4)))).isTrue();
        assertThat(health("stub_flaky")).isEqualTo("healthy");
        assertThat(status(task)).isEqualTo("pending");

        ROUTES.put("/flaky.csv", ex -> csv(null));
        executor.runDue(base.plus(Duration.ofHours(5)), id);
        assertThat(status(task)).isEqualTo("succeeded");
    }

    @Test
    void resourceGoneIsPausedUntilResume() {
        String id = "test.ingest.gone";
        ROUTES.put("/gone.csv", ex -> new Resp(404, Map.of(), new byte[0]));
        UUID task = facade.runNow(id);
        executor.runDue(now(), id);

        assertThat(status(task)).isEqualTo("blocked");
        assertThat(scope(task)).isEqualTo("RESOURCE");
        assertThat(generator.tick(now(), only(id))).isZero();
        probe.probe("stub_gone", now());
        assertThat(status(task)).isEqualTo("blocked");        // 源站探针不放行资源级暂停

        ROUTES.put("/gone.csv", ex -> csv(null));
        facade.resume(id);
        assertThat(status(task)).isEqualTo("superseded");
        executor.runDue(now(), id);
        assertThat(latestStatus(id)).isEqualTo("succeeded");
    }

    // ---------------------------------------------------------------- 租约

    @Test
    void expiredLeaseIsReapedAndOldOwnerCannotComplete() {
        String id = "test.ingest.lease";
        ResourceConfig r = catalog.resource(id).orElseThrow();
        Instant base = T0;
        repo.insertTask(NewTask.adhoc("manual", r, base, null));

        ClaimedTask first = executor.claim(base, 1, id).getFirst();
        assertThat(repo.reap(base.plus(Duration.ofMinutes(5)))).isZero();
        assertThat(repo.reap(base.plus(Duration.ofMinutes(11)))).isEqualTo(1);

        ClaimedTask second = executor.claim(base.plus(Duration.ofMinutes(11)), 1, id).getFirst();
        assertThat(second.taskId()).isEqualTo(first.taskId());
        assertThat(second.attempts()).isEqualTo(2);

        repo.renewLease(second.taskId(), second.leaseToken(), base.plus(Duration.ofMinutes(40)));
        assertThat(repo.reap(base.plus(Duration.ofMinutes(30)))).isZero();

        assertThat(repo.complete(done(first))).isFalse();
        assertThat(repo.complete(done(second))).isTrue();
        assertThat(status(first.taskId())).isEqualTo("succeeded");
    }

    // ---------------------------------------------------------------- 存档补数（P01 §3）

    @Test
    void backfillDownloadsEachPackageOnceAndSkipsCompleted() throws IOException {
        String id = "test.ingest.archived";
        String dir = "http%3A%2F%2Flocalhost%2F/";
        byte[] zip = zip(dir, "",
                dir + "20260701-0010-archived.csv", "Date,T\n202607010010,A\n",
                dir + "20260701-0000-archived.csv", "Date,T\n202607010010,A\n",
                dir + "20260701-0020-archived.csv", "Date,T\n202607010020,B\n",
                dir + "20260701-0030-archived.csv", "Date,T\n",                      // 只有表头：无效
                dir + "2021-05-19-data-dictionary.pdf", "pdf");
        // 月包：7 月每一天的版本列表都指向同一个包
        ROUTES.put("/archive/list-file-versions", ex -> new Resp(200, Map.of("Content-Type", "application/json"),
                """
                {"timestamps-zip": ["20260701"],
                 "data-files": [{"period": "M", "timestamp": "20260701", "filename": "x-202607.zip"}]}
                """.getBytes(StandardCharsets.UTF_8)));
        ROUTES.put("/archive/get-file", ex -> new Resp(200, Map.of("Content-Type", "application/zip"), zip));
        LocalDate from = LocalDate.of(2026, 7, 1);
        LocalDate to = LocalDate.of(2026, 7, 2);

        BackfillReport first = facade.backfill(id, from, to);

        assertThat(first.failures()).isEmpty();
        assertThat(first.packages()).isEqualTo(1);
        assertThat(first.newVersions()).isEqualTo(2);
        assertThat(first.seen()).isEqualTo(1);
        assertThat(first.invalid()).isEqualTo(1);
        assertThat(HITS.get("/archive/list-file-versions").get()).isEqualTo(2);
        assertThat(HITS.get("/archive/get-file").get()).isEqualTo(1);
        assertThat(count("select count(*) from raw.file where resource_id = ?", id)).isEqualTo(2);

        BackfillReport again = facade.backfill(id, from, to);

        assertThat(again.packages()).isZero();
        assertThat(again.skipped()).isEqualTo(1);
        assertThat(HITS.get("/archive/get-file").get()).isEqualTo(1);
        assertThatThrownBy(() -> facade.backfill(id, LocalDate.now(hk.citypulse.shared.time.Hkt.ZONE),
                LocalDate.now(hk.citypulse.shared.time.Hkt.ZONE))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void jobLockIsTakenOncePerName() {
        Instant t = now();

        assertThat(repo.tryLock("test-lock", t, t.plus(Duration.ofHours(1)), "a")).isTrue();
        assertThat(repo.tryLock("test-lock", t.plusSeconds(60), t.plus(Duration.ofHours(2)), "b")).isFalse();
        assertThat(repo.tryLock("test-lock", t.plus(Duration.ofHours(1)), t.plus(Duration.ofHours(3)), "b")).isTrue();
    }

    private static byte[] zip(String... nameContent) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            for (int i = 0; i < nameContent.length; i += 2) {
                out.putNextEntry(new ZipEntry(nameContent[i]));
                if (!nameContent[i].endsWith("/")) {
                    out.write(nameContent[i + 1].getBytes(StandardCharsets.UTF_8));
                }
                out.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    // ---------------------------------------------------------------- 工具

    private static Completion done(ClaimedTask t) {
        return new Completion(t.taskId(), t.leaseToken(), TaskStatus.SUCCEEDED, null, "NEW_CONTENT", null, null);
    }

    private void generate(String id, Instant t) {
        assertThat(generator.tick(t, only(id))).isEqualTo(1);
    }

    private static Predicate<ResourceConfig> only(String id) {
        return r -> r.id().equals(id);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS).plusMillis(1);
    }

    private String latestStatus(String id) {
        List<String> s = statuses(id);
        return s.getLast();
    }

    private List<String> statuses(String id) {
        return jdbc.sql("select status from ops.fetch_task where resource_id = ? order by scheduled_at, created_at")
                .param(id).query(String.class).list();
    }

    private String status(UUID task) {
        return jdbc.sql("select status from ops.fetch_task where task_id = ?").param(task).query(String.class).single();
    }

    private String scope(UUID task) {
        return jdbc.sql("select blocked_scope from ops.fetch_task where task_id = ?").param(task)
                .query(String.class).single();
    }

    private String etag(String id) {
        return jdbc.sql("select etag from ops.ingest_watermark where resource_id = ?").param(id)
                .query(String.class).single();
    }

    private String health(String source) {
        return jdbc.sql("select state from ops.source_health where source_id = ?").param(source)
                .query(String.class).single();
    }

    private int count(String sql, Object arg) {
        return jdbc.sql(sql).param(arg).query(Integer.class).single();
    }

    private static Resp csv(String etag) {
        byte[] body = "Date time,Station,Temperature\n202701041000,HK Observatory,18.1\n"
                .getBytes(StandardCharsets.UTF_8);
        return new Resp(200, etag == null ? Map.of("Content-Type", "text/csv")
                : Map.of("Content-Type", "text/csv", "ETag", etag), body);
    }

    private static void serve(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        try {
            if ("HEAD".equals(ex.getRequestMethod())) {
                ex.sendResponseHeaders(405, -1);
                return;
            }
            HITS.computeIfAbsent(path, k -> new AtomicInteger()).incrementAndGet();
            IF_NONE_MATCH.computeIfAbsent(path, k -> new CopyOnWriteArrayList<>())
                    .add(ex.getRequestHeaders().getFirst("If-None-Match"));
            Resp r = ROUTES.getOrDefault(path, e -> new Resp(404, Map.of(), new byte[0])).apply(ex);
            r.headers().forEach((k, v) -> ex.getResponseHeaders().add(k, v));
            boolean noBody = r.status() == 304 || r.body().length == 0;
            ex.sendResponseHeaders(r.status(), noBody ? -1 : r.body().length);
            if (!noBody) {
                try (OutputStream out = ex.getResponseBody()) {
                    out.write(r.body());
                }
            }
        } finally {
            ex.close();
        }
    }

    private static void writeCatalog(Path root, int port) throws IOException {
        Files.writeString(root.resolve("sources.yaml"), """
                sources:
                  - id: stub
                    hosts: [localhost]
                    rate_limit: { rps: 50, concurrency: 2 }
                    tls_profile: default
                  - id: stub_flaky
                    hosts: [localhost]
                    rate_limit: { rps: 50, concurrency: 2 }
                    tls_profile: default
                  - id: stub_gone
                    hosts: [localhost]
                    rate_limit: { rps: 50, concurrency: 2 }
                    tls_profile: default
                  - id: stub_archive
                    hosts: [localhost]
                    rate_limit: { rps: 50, concurrency: 2 }
                    tls_profile: default
                """);
        StringBuilder ds = new StringBuilder("""
                dataset:
                  id: test.ingest
                  provider: test
                  title_en: Ingest test
                  status: active
                resources:
                """);
        String every = "{ every: 10m }";
        String daily = "{ cron: \"0 30 9-12 * * *\", tz: Asia/Hong_Kong, stop_after_new_content: daily }";
        String[][] resources = {
                {"slots", "stub", every}, {"etag", "stub", every}, {"html", "stub", every},
                {"daily", "stub", daily}, {"flaky", "stub_flaky", every}, {"gone", "stub_gone", every},
                {"lease", "stub", every}};
        for (String[] r : resources) {
            ds.append("""
                      - id: test.ingest.%s
                        source: %s
                        url: http://localhost:%d/%s.csv
                        format: csv
                        classification: { shape: snapshot, publication: overwrite, access: static_file, backfill: none }
                        schedule: %s
                        freshness: { expected_interval: 10m }
                        validators: [ { expect_content: csv } ]
                    """.formatted(r[0], r[1], port, r[0], r[2]));
        }
        ds.append("""
                  - id: test.ingest.archived
                    source: stub
                    url: http://localhost:%d/archived.csv
                    format: csv
                    classification: { shape: snapshot, publication: overwrite, access: static_file, backfill: archive }
                    schedule: { every: 10m }
                    freshness: { expected_interval: 10m }
                    backfill: { via: stub_archive, earliest: 2020-01-01 }
                    validators: [ { expect_content: csv } ]
                """.formatted(port));
        Path dir = Files.createDirectories(root.resolve("test.ingest"));
        Files.writeString(dir.resolve("dataset.yaml"), ds.toString());
    }
}
