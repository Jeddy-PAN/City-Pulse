package hk.citypulse.query.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import hk.citypulse.core.api.CoreQuery;
import hk.citypulse.core.api.EntityInfo;
import hk.citypulse.core.api.MetricInfo;
import hk.citypulse.core.api.ObservationQuery;
import hk.citypulse.core.api.ObservationRecord;
import hk.citypulse.shared.time.Grain;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** QueryController 单元测试（无需 Docker）：参数默认值、latest 快照、校验与错误响应。 */
class QueryControllerTests {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-16T04:00:00Z");

    @Test
    void observationsUsesDefault24hWindowAndMin10Grain() throws Exception {
        AtomicReference<ObservationQuery> captured = new AtomicReference<>();
        UUID fileId = UUID.fromString("0193d2a0-0000-7000-8000-000000000001");
        CoreQuery stub = new CoreQuery() {
            @Override
            public List<MetricInfo> listMetrics() {
                return List.of();
            }

            @Override
            public List<EntityInfo> listEntities(String entityType) {
                return List.of();
            }

            @Override
            public List<ObservationRecord> queryObservations(ObservationQuery query) {
                captured.set(query);
                return List.of(new ObservationRecord(
                        query.metricId(),
                        "weather_station:HK Observatory",
                        Instant.parse("2026-12-16T03:50:00Z"),
                        Grain.MIN_10,
                        20.4,
                        Map.of(),
                        fileId));
            }

            @Override
            public List<ObservationRecord> latestObservations(String metricId, Grain grain) {
                return List.of();
            }
        };

        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                new QueryController(stub, Clock.fixed(FIXED_NOW, ZoneOffset.UTC))).build();

        mvc.perform(get("/api/v1/observations")
                        .param("metric", "weather.temperature")
                        .param("entity", "weather_station:HK Observatory, weather_station:Chek Lap Kok")
                        .param("limit", "99999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metricId").value("weather.temperature"))
                .andExpect(jsonPath("$.grain").value("MIN_10"))
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].value").value(20.4));

        ObservationQuery q = captured.get();
        assertThat(q.from()).isEqualTo(Instant.parse("2026-12-15T04:00:00Z"));
        assertThat(q.to()).isEqualTo(FIXED_NOW);
        assertThat(q.entityIds()).containsExactly(
                "weather_station:HK Observatory", "weather_station:Chek Lap Kok");
        assertThat(q.limit()).isEqualTo(ObservationQuery.MAX_LIMIT);
    }

    @Test
    void latestReturnsMaxTimestampAndItems() throws Exception {
        UUID fileId = UUID.fromString("0193d2a0-0000-7000-8000-000000000002");
        Instant t1 = Instant.parse("2026-12-16T03:40:00Z");
        Instant t2 = Instant.parse("2026-12-16T03:50:00Z");
        CoreQuery stub = new CoreQuery() {
            @Override
            public List<MetricInfo> listMetrics() {
                return List.of();
            }

            @Override
            public List<EntityInfo> listEntities(String entityType) {
                return List.of();
            }

            @Override
            public List<ObservationRecord> queryObservations(ObservationQuery query) {
                return List.of();
            }

            @Override
            public List<ObservationRecord> latestObservations(String metricId, Grain grain) {
                return List.of(
                        new ObservationRecord(metricId, "weather_station:Chek Lap Kok", t1, grain, 21.5, Map.of(), fileId),
                        new ObservationRecord(metricId, "weather_station:HK Observatory", t2, grain, 20.4, Map.of(), fileId));
            }
        };

        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                new QueryController(stub, Clock.fixed(FIXED_NOW, ZoneOffset.UTC))).build();

        mvc.perform(get("/api/v1/latest").param("metric", "weather.temperature"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metricId").value("weather.temperature"))
                .andExpect(jsonPath("$.grain").value("MIN_10"))
                .andExpect(jsonPath("$.latestTs").value("2026-12-16T03:50:00Z"))
                .andExpect(jsonPath("$.count").value(2));
    }

    @Test
    void invalidParametersReturnBadRequest() throws Exception {
        CoreQuery empty = new CoreQuery() {
            @Override
            public List<MetricInfo> listMetrics() {
                return List.of();
            }

            @Override
            public List<EntityInfo> listEntities(String entityType) {
                return List.of();
            }

            @Override
            public List<ObservationRecord> queryObservations(ObservationQuery query) {
                return List.of();
            }

            @Override
            public List<ObservationRecord> latestObservations(String metricId, Grain grain) {
                return List.of();
            }
        };

        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                new QueryController(empty, Clock.fixed(FIXED_NOW, ZoneOffset.UTC))).build();

        mvc.perform(get("/api/v1/observations"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());

        mvc.perform(get("/api/v1/latest"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());

        mvc.perform(get("/api/v1/observations")
                        .param("metric", "weather.temperature")
                        .param("from", "2026-12-16T04:00:00Z")
                        .param("to", "2026-12-16T04:00:00Z"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("from 必须早于 to"));

        mvc.perform(get("/api/v1/observations")
                        .param("metric", "weather.temperature")
                        .param("grain", "INVALID"))
                .andExpect(status().isBadRequest());

        mvc.perform(get("/api/v1/observations")
                        .param("metric", "weather.temperature")
                        .param("limit", "0"))
                .andExpect(status().isBadRequest());
    }
}
