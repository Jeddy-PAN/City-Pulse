package hk.citypulse.query;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import hk.citypulse.TestcontainersConfiguration;
import hk.citypulse.shared.id.Uuid7;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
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

/** Analytics 端到端集成测试：在 Testcontainers PG17 上写入样例 mart.* 数据并验证 4 个只读接口。 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@EnabledIf("dockerAvailable")
class AnalyticsIntegrationTests {

    static boolean dockerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable();
    }

    @Autowired
    WebApplicationContext wac;

    @Autowired
    JdbcClient jdbc;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(wac).build();
        jdbc.sql("delete from mart.anomaly_event").update();
        jdbc.sql("delete from mart.urban_heat_island").update();
        jdbc.sql("delete from mart.station_daily_summary").update();
        jdbc.sql("delete from mart.analysis_run").update();
    }

    @Test
    void queriesUhiAnomaliesDailySummaryAndRunsFromMartTables() throws Exception {
        UUID runId = Uuid7.next();
        Instant wFrom = Instant.parse("2026-12-10T00:00:00Z");
        Instant wTo = Instant.parse("2026-12-17T00:00:00Z");
        Instant startedAt = Instant.parse("2026-12-17T01:00:00Z");
        Instant finishedAt = Instant.parse("2026-12-17T01:00:03Z");

        jdbc.sql("""
                        insert into mart.analysis_run (
                            run_id, job_name, algo_version, window_from, window_to,
                            status, params, summary, started_at, finished_at, error_message
                        ) values (
                            :runId, 'all', 'v1', :wFrom, :wTo,
                            'succeeded', cast('{"window":"7d"}' as jsonb),
                            cast('{"observations_read":67640,"uhi_rows":2}' as jsonb),
                            :startedAt, :finishedAt, null
                        )""")
                .param("runId", runId)
                .param("wFrom", utc(wFrom))
                .param("wTo", utc(wTo))
                .param("startedAt", utc(startedAt))
                .param("finishedAt", utc(finishedAt))
                .update();

        Instant t1 = Instant.parse("2026-12-16T15:00:00Z");
        Instant t2 = Instant.parse("2026-12-16T15:10:00Z");
        jdbc.sql("""
                        insert into mart.urban_heat_island (
                            ts, grain, urban_mean, rural_mean, uhi_delta,
                            hottest_entity_id, hottest_val, coolest_entity_id, coolest_val,
                            urban_count, rural_count, run_id, algo_version
                        ) values
                        (:t1, 'MIN_10', 18.2, 16.0, 2.2,
                         'weather_station:Happy Valley', 19.1, 'weather_station:Ta Kwu Ling', 15.1,
                         10, 8, :runId, 'v1'),
                        (:t2, 'MIN_10', 18.6, 15.9, 2.7,
                         'weather_station:HK Observatory', 19.4, 'weather_station:Ta Kwu Ling', 14.9,
                         10, 8, :runId, 'v1')""")
                .param("t1", utc(t1))
                .param("t2", utc(t2))
                .param("runId", runId)
                .update();

        jdbc.sql("""
                        insert into mart.anomaly_event (
                            event_id, metric_id, entity_id, ts, detector,
                            observed_val, baseline_val, z_score, severity, details, run_id, algo_version
                        ) values
                        (:e1, 'weather.temperature', 'weather_station:Tai Mo Shan', :t1, 'spatial_mad',
                         9.2, 17.5, -5.8, 'critical', cast('{"station_tag":"mountain","mad":1.1}' as jsonb), :runId, 'v1'),
                        (:e2, 'weather.wind_speed', 'weather_station:Waglan Island', :t2, 'temporal_jump',
                         48.5, 22.0, 26.5, 'critical', cast('{"delta":26.5,"station_tag":"rural"}' as jsonb), :runId, 'v1')""")
                .param("e1", Uuid7.next())
                .param("e2", Uuid7.next())
                .param("t1", utc(t1))
                .param("t2", utc(t2))
                .param("runId", runId)
                .update();

        LocalDate d1 = LocalDate.of(2026, 12, 16);
        LocalDate d2 = LocalDate.of(2026, 12, 15);
        jdbc.sql("""
                        insert into mart.station_daily_summary (
                            day_hkt, metric_id, entity_id, sample_count,
                            mean_val, min_val, max_val, p50_val, stddev_val, run_id, algo_version
                        ) values
                        (:d1, 'weather.temperature', 'weather_station:HK Observatory', 144,
                         19.5, 16.2, 23.1, 19.4, 1.8, :runId, 'v1'),
                        (:d1, 'weather.temperature', 'weather_station:Single Sample', 1,
                         17.0, 17.0, 17.0, 17.0, null, :runId, 'v1'),
                        (:d2, 'weather.temperature', 'weather_station:HK Observatory', 140,
                         18.9, 15.8, 22.0, 18.8, 1.5, :runId, 'v1')""")
                .param("d1", d1)
                .param("d2", d2)
                .param("runId", runId)
                .update();

        mvc.perform(get("/api/v1/analytics/uhi"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grain").value("MIN_10"))
                .andExpect(jsonPath("$.count").value(2))
                .andExpect(jsonPath("$.items[0].uhiDelta").value(2.2))
                .andExpect(jsonPath("$.items[1].uhiDelta").value(2.7));

        mvc.perform(get("/api/v1/analytics/anomalies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(2))
                .andExpect(jsonPath("$.items[*].entityId", hasItem("weather_station:Tai Mo Shan")))
                .andExpect(jsonPath("$.items[*].entityId", hasItem("weather_station:Waglan Island")));

        mvc.perform(get("/api/v1/analytics/anomalies").param("excludeMountain", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].entityId").value("weather_station:Waglan Island"))
                .andExpect(jsonPath("$.items[*].entityId", not(hasItem("weather_station:Tai Mo Shan"))));

        mvc.perform(get("/api/v1/analytics/anomalies").param("detector", "temporal_jump"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].detector").value("temporal_jump"));

        mvc.perform(get("/api/v1/analytics/daily-summary").param("metric", "weather.temperature"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dayHkt").value("2026-12-16"))
                .andExpect(jsonPath("$.availableDays[0]").value("2026-12-16"))
                .andExpect(jsonPath("$.availableDays[1]").value("2026-12-15"))
                .andExpect(jsonPath("$.count").value(2))
                .andExpect(jsonPath("$.items[0].entityId").value("weather_station:HK Observatory"))
                .andExpect(jsonPath("$.items[0].stddevVal").value(1.8))
                .andExpect(jsonPath("$.items[1].entityId").value("weather_station:Single Sample"));

        mvc.perform(get("/api/v1/analytics/runs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].status").value("succeeded"))
                .andExpect(jsonPath("$.items[0].summary.observations_read").value(67640));
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
