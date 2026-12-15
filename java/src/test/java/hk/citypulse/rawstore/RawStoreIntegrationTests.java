package hk.citypulse.rawstore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hk.citypulse.TestcontainersConfiguration;
import hk.citypulse.rawstore.api.BundleLandingRequest;
import hk.citypulse.rawstore.api.BundleLandingResult;
import hk.citypulse.rawstore.api.ContentInspector;
import hk.citypulse.rawstore.api.RawBundleLanded;
import hk.citypulse.rawstore.api.RawContent;
import hk.citypulse.shared.hash.Sha256;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import hk.citypulse.rawstore.api.LandingOutcome;
import hk.citypulse.rawstore.api.LandingRequest;
import hk.citypulse.rawstore.api.LandingResult;
import hk.citypulse.rawstore.api.QuarantineRequest;
import hk.citypulse.rawstore.api.RawFileLanded;
import hk.citypulse.rawstore.api.RawFileQuarantined;
import hk.citypulse.rawstore.api.RawFileView;
import hk.citypulse.rawstore.api.RawMode;
import hk.citypulse.rawstore.api.RawStore;
import hk.citypulse.rawstore.api.RawTimelineAdjusted;
import hk.citypulse.rawstore.api.VersionKey;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.testcontainers.DockerClientFactory;

/** 原始层落地、读取、事件（D03）。需要 Docker，没有时自动跳过。 */
@SpringBootTest(properties = {"citypulse.rawstore.local-fs.root=" + RawStoreIntegrationTests.ROOT,
        "citypulse.rawstore.bundle-batch-size=2"})
@Import(TestcontainersConfiguration.class)
@RecordApplicationEvents
@EnabledIf("dockerAvailable")
class RawStoreIntegrationTests {

    static final String ROOT = "target/test-rawstore";
    static final Instant T0 = Instant.parse("2026-12-11T02:00:00Z");   // 10:00 HKT

    static boolean dockerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable();
    }

    @Autowired
    RawStore raw;

    @Autowired
    ApplicationEvents events;

    @Autowired
    JdbcClient jdbc;

    // ---------------------------------------------------------------- 时间线

    @Test
    void newSeenNew() {
        VersionKey k = key();
        assertThat(land(k, 0, "A").outcome()).isEqualTo(LandingOutcome.NEW_VERSION);
        assertThat(land(k, 10, "A").outcome()).isEqualTo(LandingOutcome.SEEN);
        assertThat(land(k, 20, "B").outcome()).isEqualTo(LandingOutcome.NEW_VERSION);

        assertThat(timeline(k)).containsExactly("A 0-10", "B 20-20");
        assertThat(events.stream(RawFileLanded.class)).hasSize(2);
    }

    @Test
    void contentChangingBackReusesBlob() {
        VersionKey k = key();
        land(k, 0, "A");
        land(k, 10, "B");
        land(k, 20, "A");

        assertThat(timeline(k)).containsExactly("A 0-0", "B 10-10", "A 20-20");
        assertThat(count("select count(*) from raw.blob where resource_id = :r", k)).isEqualTo(2);
    }

    @Test
    void lateArrivalInsideConfirmedIntervalSplits() {
        VersionKey k = key();
        land(k, 0, "A");
        land(k, 20, "A");                       // A[0,20]，确认点 0、20
        LandingResult r = land(k, 10, "B");     // 迟到的 B 插在中间

        assertThat(r.outcome()).isEqualTo(LandingOutcome.SPLIT);
        assertThat(timeline(k)).containsExactly("A 0-0", "B 10-10", "A 20-20");
        List<RawFileView> v = raw.versions(k, at(-60), at(60));
        assertThat(v.get(2).derivedFrom()).isEqualTo(v.get(0).fileId());
        assertThat(v.get(2).startUncertain()).isFalse();
        assertThat(events.stream(RawFileLanded.class)).hasSize(3);
        assertThat(events.stream(RawTimelineAdjusted.class))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.kind()).isEqualTo(RawTimelineAdjusted.Kind.SPLIT);
                    assertThat(e.affectedFrom()).isEqualTo(at(10));
                    assertThat(e.affectedTo()).isEqualTo(at(20));
                });
    }

    @Test
    void earlierSameContentExtendsBackwards() {
        VersionKey k = key();
        land(k, 10, "A");
        LandingResult r = land(k, 5, "A");

        assertThat(r.outcome()).isEqualTo(LandingOutcome.EXTENDED);
        assertThat(timeline(k)).containsExactly("A 5-10");
        assertThat(events.stream(RawTimelineAdjusted.class))
                .singleElement()
                .satisfies(e -> assertThat(e.kind()).isEqualTo(RawTimelineAdjusted.Kind.EXTENDED));
    }

    @Test
    void sameInstantDifferentContentIsConflict() {
        VersionKey k = key();
        land(k, 0, "A");
        LandingResult r = land(k, 0, "B");

        assertThat(r.outcome()).isEqualTo(LandingOutcome.CONFLICT);
        assertThat(timeline(k)).containsExactly("A 0-0");
        assertThat(count("select count(*) from raw.file where resource_id = :r and conflict", k)).isEqualTo(1);
        assertThat(events.stream(RawFileQuarantined.class))
                .singleElement()
                .satisfies(e -> assertThat(e.stage()).isEqualTo("timeline"));
    }

    @Test
    void notModifiedExtendsLatestVersion() {
        VersionKey k = key();
        land(k, 0, "A");
        raw.recordSighting(k, at(10), RawMode.LIVE);

        assertThat(timeline(k)).containsExactly("A 0-10");
    }

    @Test
    void emptyIntervalReturnsNothing() {
        VersionKey k = key();
        land(k, 0, "A");
        land(k, 20, "A");

        assertThat(raw.versions(k, at(10), at(10))).isEmpty();
        assertThat(raw.versions(k, at(10), at(11))).hasSize(1);
    }

    // ---------------------------------------------------------------- 存储与读取

    @Test
    void openReturnsOriginalBytesStoredCompressed() {
        VersionKey k = key();
        String body = "Date time,Automatic Weather Station,Air Temperature(degree Celsius)\n202612111000,HK Observatory,19.7\n";
        UUID id = land(k, 0, body).fileId();

        assertThat(new String(raw.open(id).bytes(), StandardCharsets.UTF_8)).isEqualTo(body);
        String storageKey = jdbc.sql("""
                        select b.storage_key from raw.file f join raw.blob b on b.blob_id = f.blob_id
                        where f.file_id = :id""")
                .param("id", id).query(String.class).single();
        assertThat(storageKey).endsWith(".csv.zst").contains("/dt=2026-12-11/100000_");
        assertThat(Files.isRegularFile(Path.of(ROOT).resolve(storageKey))).isTrue();
    }

    @Test
    void quarantineStoresBodyAndPublishesEvent() {
        String resource = key().resourceId();
        var result = raw.quarantine(new QuarantineRequest(resource, "test.raw", "CONTENT_MISMATCH", "html",
                "<!DOCTYPE html>".getBytes(StandardCharsets.UTF_8), at(0), "https://example.org/a.csv", 200));

        String storageKey = jdbc.sql("select storage_key from raw.quarantine where quarantine_id = :id")
                .param("id", result.quarantineId()).query(String.class).single();
        assertThat(storageKey).startsWith("quarantine/test.raw/").endsWith(".html.zst");
        assertThat(Files.isRegularFile(Path.of(ROOT).resolve(storageKey))).isTrue();
        assertThat(events.stream(RawFileQuarantined.class))
                .singleElement()
                .satisfies(e -> assertThat(e.stage()).isEqualTo("ingest"));
    }

    @Test
    void archiveModeIsRejected() {
        VersionKey k = key();
        assertThatThrownBy(() -> raw.land(request(k, 0, "A", RawMode.ARCHIVE)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---------------------------------------------------------------- 存档包（D03 §6）

    @Test
    void bundleExtendsLiveVersionAndAddsMissedOne() throws IOException {
        VersionKey k = key();
        land(k, 5, "B");
        Path zip = zip(DIR, "",                                   // 目录条目：跳过
                DIR + "20261211-1003-a.csv", "B",                // 条目故意乱序
                DIR + "20261211-0958-a.csv", "A",
                DIR + "20261211-1000-a.csv", "A",
                DIR + "20261211-1001-a.csv", "#header only",     // 无效：不进时间线
                DIR + "20250312-0000-data-dictionary.pdf", "pdf",
                DIR + "2021-05-19-data-dictionary.pdf", "pdf",
                DIR + "readme.txt", "?");

        BundleLandingResult r = raw.landBundle(bundle(k, zip), INSPECT);

        assertThat(timeline(k)).containsExactly("A -2-0", "B 3-5");
        assertThat(r.alreadyComplete()).isFalse();
        assertThat(r.counts().dataFiles()).isEqualTo(4);
        assertThat(r.counts().newVersions()).isEqualTo(1);
        assertThat(r.counts().seen()).isEqualTo(1);
        assertThat(r.counts().extended()).isEqualTo(1);
        assertThat(r.counts().invalid()).isEqualTo(1);
        assertThat(r.counts().dictionary()).isEqualTo(2);
        assertThat(r.counts().unknown()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from raw.bundle_member where bundle_id = :b").param("b", r.bundleId())
                .query(Long.class).single()).isEqualTo(5);
        assertThat(events.stream(RawBundleLanded.class)).singleElement().satisfies(e -> {
            assertThat(e.affectedFrom()).isEqualTo(at(-2));
            assertThat(e.affectedTo()).isEqualTo(at(5));
            assertThat(e.timeFrom()).isEqualTo(at(-2));
            assertThat(e.timeTo()).isEqualTo(at(3));
        });

        BundleLandingResult again = raw.landBundle(bundle(k, zip), INSPECT);
        assertThat(again.alreadyComplete()).isTrue();
        assertThat(again.counts()).isEqualTo(r.counts());
        assertThat(events.stream(RawBundleLanded.class)).hasSize(1);
        assertThat(raw.hasCompleteBundle(k.resourceId(), "D", "20261211")).isTrue();
    }

    /** 中途失败后续跑：已提交的批次不重放，结果与一次跑完相同（D03 §6.1）。批大小在本类设为 2。 */
    @Test
    void bundleResumesFromLastCommittedBatch() throws IOException {
        VersionKey k = key();
        Path zip = zip(DIR + "20261211-1004-a.csv", "E", DIR + "20261211-1000-a.csv", "A",
                DIR + "20261211-1003-a.csv", "D", DIR + "20261211-1001-a.csv", "B",
                DIR + "20261211-1002-a.csv", "C");
        AtomicInteger calls = new AtomicInteger();
        ContentInspector failing = b -> {
            if (calls.incrementAndGet() == 3) {
                throw new IllegalStateException("boom");
            }
            return INSPECT.inspect(b);
        };

        assertThatThrownBy(() -> raw.landBundle(bundle(k, zip), failing)).hasMessage("boom");
        assertThat(jdbc.sql("select status || ':' || last_committed_seq from raw.bundle where resource_id = :r")
                .param("r", k.resourceId()).query(String.class).single()).isEqualTo("landing:2");
        assertThat(timeline(k)).containsExactly("A 0-0", "B 1-1");

        BundleLandingResult r = raw.landBundle(bundle(k, zip), INSPECT);

        assertThat(timeline(k)).containsExactly("A 0-0", "B 1-1", "C 2-2", "D 3-3", "E 4-4");
        assertThat(r.counts().dataFiles()).isEqualTo(5);
        assertThat(r.counts().newVersions()).isEqualTo(5);
        List<String> members = new ArrayList<>();
        raw.forEachNewMember(r.bundleId(), (RawContent c) -> members.add(new String(c.bytes(), StandardCharsets.UTF_8)));
        assertThat(members).containsExactly("A", "B", "C", "D", "E");
    }

    static final String DIR = "https%3A%2F%2Fexample.org%2F/";

    /** 存档成员：以 # 开头的当作只有表头的空文件。 */
    static final ContentInspector INSPECT = b -> b.length > 0 && b[0] == '#'
            ? ContentInspector.Inspection.invalid("header only")
            : ContentInspector.Inspection.valid(Sha256.hex(b));

    static BundleLandingRequest bundle(VersionKey k, Path zip) {
        return new BundleLandingRequest(k, "test.raw", "D", "20261211", zip, at(30),
                "https://example.org/get-file?time=20261211", Set.of("a.csv"), null);
    }

    /** 参数依次为 条目名、内容；条目名以 / 结尾的是目录条目。 */
    static Path zip(String... nameContent) throws IOException {
        Path file = Files.createTempFile("bundle-", ".zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file))) {
            for (int i = 0; i < nameContent.length; i += 2) {
                out.putNextEntry(new ZipEntry(nameContent[i]));
                if (!nameContent[i].endsWith("/")) {
                    out.write(nameContent[i + 1].getBytes(StandardCharsets.UTF_8));
                }
                out.closeEntry();
            }
        }
        return file;
    }

    // ---------------------------------------------------------------- 工具

    /** 每个测试用不同的资源 ID，互不干扰。 */
    static VersionKey key() {
        return VersionKey.of("test.raw.r" + UUID.randomUUID().toString().substring(0, 8));
    }

    static Instant at(int minute) {
        return T0.plus(Duration.ofMinutes(minute));
    }

    LandingResult land(VersionKey k, int minute, String content) {
        return raw.land(request(k, minute, content, RawMode.LIVE));
    }

    static LandingRequest request(VersionKey k, int minute, String content, RawMode mode) {
        return new LandingRequest(k, "test.raw", "csv", mode, content.getBytes(StandardCharsets.UTF_8), null,
                at(minute), null, "https://example.org/a.csv", "https://example.org/a.csv", 200,
                Map.of("ETag", "\"x\""), "csv", null);
    }

    /** 时间线写成 "内容 起-止(分钟)"，内容取原文首字母。 */
    List<String> timeline(VersionKey k) {
        return raw.versions(k, at(-60), at(60)).stream()
                .map(v -> new String(raw.open(v.fileId()).bytes(), StandardCharsets.UTF_8).substring(0, 1) + " "
                        + Duration.between(T0, v.firstSeenAt()).toMinutes() + "-"
                        + Duration.between(T0, v.lastSeenAt()).toMinutes())
                .toList();
    }

    long count(String sql, VersionKey k) {
        return jdbc.sql(sql).param("r", k.resourceId()).query(Long.class).single();
    }
}
