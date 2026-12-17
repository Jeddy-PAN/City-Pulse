package hk.citypulse.process;

import static org.assertj.core.api.Assertions.assertThat;

import hk.citypulse.TestcontainersConfiguration;
import hk.citypulse.core.api.CoreQuery;
import hk.citypulse.core.api.ObservationQuery;
import hk.citypulse.core.api.ObservationRecord;
import hk.citypulse.process.api.FileProcessResult;
import hk.citypulse.process.api.ProcessFacade;
import hk.citypulse.process.api.ProcessStatus;
import hk.citypulse.process.api.ResourceProcessReport;
import hk.citypulse.rawstore.api.BundleLandingRequest;
import hk.citypulse.rawstore.api.BundleLandingResult;
import hk.citypulse.rawstore.api.ContentInspector;
import hk.citypulse.rawstore.api.LandingRequest;
import hk.citypulse.rawstore.api.LandingResult;
import hk.citypulse.rawstore.api.RawMode;
import hk.citypulse.rawstore.api.RawStore;
import hk.citypulse.rawstore.api.VersionKey;
import hk.citypulse.shared.hash.Sha256;
import hk.citypulse.shared.time.Grain;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.DockerClientFactory;

/** Process 模块端到端集成测试：RawFileLanded / RawBundleLanded 消费、非主变体跳过、幂等重跑与失败隔离（P02 §2、§4）。 */
@SpringBootTest(properties = {"citypulse.rawstore.local-fs.root=target/test-process-raw"})
@Import(TestcontainersConfiguration.class)
@EnabledIf("dockerAvailable")
class ProcessIntegrationTests {

    static boolean dockerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable();
    }

    @Autowired
    RawStore raw;

    @Autowired
    CoreQuery core;

    @Autowired
    ProcessFacade process;

    @Autowired
    JdbcClient jdbc;

    @Test
    void rawFileLandedProcessesTemperatureWindAndVisibility() throws Exception {
        String tempCsv = """
                Date time,Automatic Weather Station,Air Temperature(degree Celsius)
                202612151000,HK Observatory,21.4
                202612151000,Tai Mo Shan,N/A
                """;
        LandingResult tempLanded = landCsv("hko.regional_weather.temperature", "en",
                Instant.parse("2026-12-15T02:02:00Z"), tempCsv);

        String windCsv = """
                Date time,Automatic Weather Station,10-Minute Mean Wind Direction(Compass points),10-Minute Mean Speed(km/hour),10-Minute Maximum Gust(km/hour)
                202612151000,Central Pier,East,24,40
                202612151000,Sha Tin,Calm,3,
                """;
        LandingResult windLanded = landCsv("hko.regional_weather.wind", "en",
                Instant.parse("2026-12-15T02:02:00Z"), windCsv);

        String visCsv = "\uFEFF\"Date time\",\"Automatic Weather Station\",\"10 minute mean visibility\"\r\n"
                + "202612151000,Central,\"30 km\"\r\n";
        LandingResult visLanded = landCsv("hko.regional_weather.visibility", "en",
                Instant.parse("2026-12-15T02:02:00Z"), visCsv);

        awaitUntil(() -> "succeeded".equals(statusOf(tempLanded.fileId()))
                && "succeeded".equals(statusOf(windLanded.fileId()))
                && "succeeded".equals(statusOf(visLanded.fileId())));

        Instant obsTime = Instant.parse("2026-12-15T02:00:00Z"); // 10:00 HKT
        List<ObservationRecord> temps = core.queryObservations(new ObservationQuery(
                "weather.temperature", List.of(), obsTime, obsTime.plusSeconds(1), Grain.MIN_10, 100));
        assertThat(temps).singleElement().satisfies(r -> {
            assertThat(r.entityId()).isEqualTo("weather_station:HK Observatory");
            assertThat(r.value()).isEqualTo(21.4);
            assertThat(r.sourceFileId()).isEqualTo(tempLanded.fileId());
        });

        List<ObservationRecord> speeds = core.queryObservations(new ObservationQuery(
                "weather.wind.speed", List.of(), obsTime, obsTime.plusSeconds(1), Grain.MIN_10, 100));
        assertThat(speeds).hasSize(2);
        assertThat(speeds.get(0).attrs()).containsEntry("wind_direction", "East");
        assertThat(speeds.get(1).attrs()).containsEntry("wind_direction", "Calm");

        List<ObservationRecord> vis = core.queryObservations(new ObservationQuery(
                "weather.visibility", List.of("weather_station:Central"),
                obsTime, obsTime.plusSeconds(1), Grain.MIN_10, 100));
        assertThat(vis).singleElement().satisfies(r -> assertThat(r.value()).isEqualTo(30.0));
    }

    @Test
    void rawFileLandedSkipsNonPrimaryTcVariant() throws Exception {
        String tcCsv = """
                日期時間,自動氣象站,氣溫(攝氏)
                202612141000,香港天文台,22.0
                """;
        LandingResult landed = landCsv("hko.regional_weather.temperature", "tc",
                Instant.parse("2026-12-14T02:02:00Z"), tcCsv);

        awaitUntil(() -> "skipped".equals(statusOf(landed.fileId())));

        long writtenByFile = jdbc.sql("select count(*) from core.observation where source_file_id = :id")
                .param("id", landed.fileId())
                .query(Long.class)
                .single();
        assertThat(writtenByFile).isZero();
    }

    @Test
    void rawBundleLandedProcessesAllNewMembers(@TempDir Path tempDir) throws Exception {
        Path zipPath = tempDir.resolve("20261213_temp.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath))) {
            addZipEntry(zos, "20261213-0808-latest_1min_temperature.csv", """
                    Date time,Automatic Weather Station,Air Temperature(degree Celsius)
                    202612130800,HK Observatory,18.2
                    """);
            addZipEntry(zos, "20261213-0818-latest_1min_temperature.csv", """
                    Date time,Automatic Weather Station,Air Temperature(degree Celsius)
                    202612130810,HK Observatory,18.5
                    """);
        }

        BundleLandingResult bundle = raw.landBundle(
                new BundleLandingRequest(
                        new VersionKey("hko.regional_weather.temperature", "en", ""),
                        "hko.regional_weather",
                        "D",
                        "20261213",
                        zipPath,
                        Instant.parse("2026-12-14T02:00:00Z"),
                        "https://app.data.gov.hk/v1/historical-archive/get-file",
                        Set.of("latest_1min_temperature.csv"),
                        null),
                bytes -> ContentInspector.Inspection.valid(Sha256.hex(bytes)));

        assertThat(bundle.counts().newVersions()).isEqualTo(2);

        Instant from = Instant.parse("2026-12-13T00:00:00Z"); // 08:00 HKT
        Instant to = Instant.parse("2026-12-13T00:20:00Z");   // 08:20 HKT
        awaitUntil(() -> core.queryObservations(new ObservationQuery(
                "weather.temperature", List.of("weather_station:HK Observatory"), from, to, Grain.MIN_10, 100))
                .size() == 2);

        List<ObservationRecord> records = core.queryObservations(new ObservationQuery(
                "weather.temperature", List.of("weather_station:HK Observatory"), from, to, Grain.MIN_10, 100));
        assertThat(records).extracting(ObservationRecord::value).containsExactly(18.2, 18.5);

        long succeededMembers = jdbc.sql("""
                        select count(*) from process.file_status
                        where file_id in (select file_id from raw.bundle_member where bundle_id = :bid and file_id is not null)
                          and status = 'succeeded'""")
                .param("bid", bundle.bundleId())
                .query(Long.class)
                .single();
        assertThat(succeededMembers).isEqualTo(2);
    }

    @Test
    void processResourceAndProcessFileAreIdempotent() throws Exception {
        String humCsv = """
                Date time,Automatic Weather Station,Relative Humidity(percent)
                202612120900,HK Observatory,75
                """;
        Instant fetchedAt = Instant.parse("2026-12-12T01:02:00Z");
        LandingResult landed = landCsv("hko.regional_weather.humidity", "en", fetchedAt, humCsv);
        awaitUntil(() -> "succeeded".equals(statusOf(landed.fileId())));

        ResourceProcessReport skipRun = process.processResource(
                "hko.regional_weather.humidity",
                fetchedAt.minusSeconds(60),
                fetchedAt.plusSeconds(60),
                false);
        assertThat(skipRun.totalFiles()).isEqualTo(1);
        assertThat(skipRun.skipped()).isEqualTo(1);
        assertThat(skipRun.succeeded()).isZero();

        ResourceProcessReport forceRun = process.processResource(
                "hko.regional_weather.humidity",
                fetchedAt.minusSeconds(60),
                fetchedAt.plusSeconds(60),
                true);
        assertThat(forceRun.totalFiles()).isEqualTo(1);
        assertThat(forceRun.succeeded()).isEqualTo(1);
        assertThat(forceRun.totalRowsWritten()).isEqualTo(1);

        FileProcessResult singleRun = process.processFile(landed.fileId());
        assertThat(singleRun.status()).isEqualTo(ProcessStatus.SUCCEEDED);
        assertThat(singleRun.rowsWritten()).isEqualTo(1);

        Instant obsTime = Instant.parse("2026-12-12T01:00:00Z");
        List<ObservationRecord> records = core.queryObservations(new ObservationQuery(
                "weather.humidity", List.of("weather_station:HK Observatory"),
                obsTime, obsTime.plusSeconds(1), Grain.MIN_10, 100));
        assertThat(records).singleElement().satisfies(r -> assertThat(r.value()).isEqualTo(75.0));
    }

    @Test
    void malformedCsvMarksFailedWithoutCrashing() throws Exception {
        String badCsv = """
                Date time,Automatic Weather Station,Mean Sea Level Pressure(hPa)
                202612110900,HK Observatory,not_a_float
                """;
        LandingResult landed = landCsv("hko.regional_weather.pressure", "en",
                Instant.parse("2026-12-11T01:02:00Z"), badCsv);

        awaitUntil(() -> "failed".equals(statusOf(landed.fileId())));

        String error = jdbc.sql("select error from process.file_status where file_id = :id")
                .param("id", landed.fileId())
                .query(String.class)
                .single();
        assertThat(error).contains("无法解析");
    }

    private LandingResult landCsv(String resourceId, String variant, Instant fetchedAt, String csv) {
        return raw.land(new LandingRequest(
                new VersionKey(resourceId, variant, ""),
                "hko.regional_weather",
                "csv",
                RawMode.LIVE,
                csv.getBytes(StandardCharsets.UTF_8),
                null,
                fetchedAt,
                null,
                "https://example.org/" + resourceId,
                "https://example.org/" + resourceId,
                200,
                Map.of(),
                "csv",
                null));
    }

    private String statusOf(UUID fileId) {
        return jdbc.sql("select status from process.file_status where file_id = :id")
                .param("id", fileId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    private static void addZipEntry(ZipOutputStream zos, String name, String content) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static void awaitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
