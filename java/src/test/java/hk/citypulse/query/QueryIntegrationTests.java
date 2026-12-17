package hk.citypulse.query;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import hk.citypulse.TestcontainersConfiguration;
import hk.citypulse.core.api.CoreWriter;
import hk.citypulse.core.api.EntityInfo;
import hk.citypulse.core.api.MetricInfo;
import hk.citypulse.core.api.ObservationPoint;
import hk.citypulse.shared.id.Uuid7;
import hk.citypulse.shared.time.Grain;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.DockerClientFactory;

/** Query 模块集成测试：验证真实 Web 层路由、序列化与 Core 数据查询（P02 §3、§4）。 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@EnabledIf("dockerAvailable")
class QueryIntegrationTests {

    static boolean dockerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable();
    }

    @Autowired
    WebApplicationContext wac;

    @Autowired
    CoreWriter coreWriter;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(wac).build();
    }

    @Test
    void queriesMetricsEntitiesAndObservationsEndToEnd() throws Exception {
        MetricInfo temp = new MetricInfo("weather.temperature", "hko.regional_weather",
                "hko.regional_weather.temperature", "degC", Grain.MIN_10, "Air temperature");
        coreWriter.ensureMetric(temp);

        EntityInfo hko = EntityInfo.simple("weather_station", "HK Observatory");
        EntityInfo clk = EntityInfo.simple("weather_station", "Chek Lap Kok");
        coreWriter.ensureEntities(List.of(hko, clk));

        Instant t1 = Instant.parse("2026-12-15T15:40:00Z");
        Instant t2 = Instant.parse("2026-12-15T15:50:00Z");
        UUID fileId = Uuid7.next();
        coreWriter.upsertObservations(List.of(
                new ObservationPoint(temp.metricId(), hko.entityId(), t1, Grain.MIN_10, 20.5, Map.of(), fileId),
                new ObservationPoint(temp.metricId(), clk.entityId(), t1, Grain.MIN_10, 21.7, Map.of(), fileId),
                new ObservationPoint(temp.metricId(), hko.entityId(), t2, Grain.MIN_10, 20.3, Map.of(), fileId)));

        mvc.perform(get("/api/v1/metrics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.metricId=='weather.temperature')].unit", hasItem("degC")));

        mvc.perform(get("/api/v1/entities").param("type", "weather_station"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.entityId=='weather_station:HK Observatory')].nameEn",
                        hasItem("HK Observatory")));

        mvc.perform(get("/api/v1/observations")
                        .param("metric", "weather.temperature")
                        .param("entity", "weather_station:HK Observatory")
                        .param("from", "2026-12-15T15:40:00Z")
                        .param("to", "2026-12-15T16:00:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metricId").value("weather.temperature"))
                .andExpect(jsonPath("$.grain").value("MIN_10"))
                .andExpect(jsonPath("$.count").value(2))
                .andExpect(jsonPath("$.items[0].value").value(20.5))
                .andExpect(jsonPath("$.items[1].value").value(20.3));

        mvc.perform(get("/api/v1/latest").param("metric", "weather.temperature"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metricId").value("weather.temperature"))
                .andExpect(jsonPath("$.latestTs").value("2026-12-15T15:50:00Z"))
                .andExpect(jsonPath("$.count").value(2))
                .andExpect(jsonPath("$.items[?(@.entityId=='weather_station:HK Observatory')].value", hasItem(20.3)))
                .andExpect(jsonPath("$.items[?(@.entityId=='weather_station:Chek Lap Kok')].value", hasItem(21.7)));
    }
}
