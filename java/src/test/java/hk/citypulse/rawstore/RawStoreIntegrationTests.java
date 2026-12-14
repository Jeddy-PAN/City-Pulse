package hk.citypulse.rawstore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hk.citypulse.TestcontainersConfiguration;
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
@SpringBootTest(properties = "citypulse.rawstore.local-fs.root=" + RawStoreIntegrationTests.ROOT)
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
