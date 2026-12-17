package hk.citypulse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import hk.citypulse.rawstore.api.LandingRequest;
import hk.citypulse.rawstore.api.LandingResult;
import hk.citypulse.rawstore.api.RawMode;
import hk.citypulse.rawstore.api.RawStore;
import hk.citypulse.rawstore.api.VersionKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.DockerClientFactory;

/** immd.daily_passenger 端到端集成测试（P07 §1.2）：RawStore 落地 → Process 解析分片入库 → /api/v1/* 查询。 */
@SpringBootTest(properties = {"citypulse.rawstore.local-fs.root=target/test-immd-raw"})
@Import(TestcontainersConfiguration.class)
@EnabledIf("dockerAvailable")
class ImmdEndToEndIntegrationTests {

    static boolean dockerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable();
    }

    @Autowired
    RawStore raw;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    WebApplicationContext wac;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(wac).build();
    }

    @Test
    void ingestsImmdCsvAndServesMetricsEntitiesLatestAndObservations() throws Exception {
        String csv = "\uFEFF"
                + "Date,Control Point,Arrival / Departure,Hong Kong Residents,Mainland Visitors,Other Visitors,Total,\r\n"
                + "15-12-2026,Airport,Arrival,\"31,200\",\"8,400\",\"5,100\",\"44,700\",\r\n"
                + "16-12-2026,Airport,Arrival,\"32,500\",\"9,100\",\"5,300\",\"46,900\",\r\n"
                + "16-12-2026,Macau Ferry Terminal,Arrival,\"1,200\",350,150,\"1,700\",\r\n"
                + "16-12-2026,Lok Ma Chau,Arrival,\"2,100\",800,N/A,\"2,900\",\r\n"
                + "16-12-2026,Lok Ma Chau Spur Line,Departure,\"18,000\",\"12,000\",400,\"30,400\",\r\n";

        LandingResult landed = raw.land(new LandingRequest(
                new VersionKey("immd.daily_passenger.main", "en", ""),
                "immd.daily_passenger",
                "csv",
                RawMode.LIVE,
                csv.getBytes(StandardCharsets.UTF_8),
                null,
                Instant.parse("2026-12-17T01:30:00Z"),
                null,
                "https://example.org/immd.csv",
                "https://example.org/immd.csv",
                200,
                Map.of(),
                "csv",
                null));

        awaitUntil(() -> "succeeded".equals(statusOf(landed.fileId())));

        mvc.perform(get("/api/v1/metrics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.datasetId=='immd.daily_passenger')].metricId", hasItems(
                        "border.passengers.arrival.total",
                        "border.passengers.arrival.hk_residents",
                        "border.passengers.arrival.mainland_visitors",
                        "border.passengers.arrival.other_visitors",
                        "border.passengers.departure.total",
                        "border.passengers.departure.hk_residents",
                        "border.passengers.departure.mainland_visitors",
                        "border.passengers.departure.other_visitors")));

        mvc.perform(get("/api/v1/entities").param("type", "control_point"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].entityId", hasItems(
                        "control_point:Airport",
                        "control_point:Macao Ferry Terminal",
                        "control_point:Huanggang",
                        "control_point:Lok Ma Chau Spur Line")))
                .andExpect(jsonPath("$.items[*].entityId", not(hasItem("control_point:Macau Ferry Terminal"))))
                .andExpect(jsonPath("$.items[*].entityId", not(hasItem("control_point:Lok Ma Chau"))));

        // 2026-12-16 00:00 HKT == 2026-12-15T16:00:00Z
        mvc.perform(get("/api/v1/latest")
                        .param("metric", "border.passengers.arrival.total")
                        .param("grain", "DAY"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grain").value("DAY"))
                .andExpect(jsonPath("$.latestTs").value("2026-12-15T16:00:00Z"))
                .andExpect(jsonPath("$.items[?(@.entityId=='control_point:Airport')].value", hasItem(46900.0)))
                .andExpect(jsonPath("$.items[?(@.entityId=='control_point:Huanggang')].value", hasItem(2900.0)));

        mvc.perform(get("/api/v1/observations")
                        .param("metric", "border.passengers.arrival.total")
                        .param("entity", "control_point:Airport")
                        .param("grain", "DAY")
                        .param("from", "2026-12-14T00:00:00Z")
                        .param("to", "2026-12-16T00:00:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grain").value("DAY"))
                .andExpect(jsonPath("$.count").value(2))
                .andExpect(jsonPath("$.items[0].value").value(44700.0))
                .andExpect(jsonPath("$.items[1].value").value(46900.0));
    }

    private String statusOf(UUID fileId) {
        return jdbc.sql("select status from process.file_status where file_id = :id")
                .param("id", fileId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    private static void awaitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
