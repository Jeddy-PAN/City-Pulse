package hk.citypulse.query.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import hk.citypulse.shared.time.Grain;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** AnalyticsController 单元测试（无需 Docker）：默认值、参数校验 400、excludeMountain 透传与响应结构。 */
class AnalyticsControllerTests {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-17T04:00:00Z");
    private static final UUID RUN_ID = UUID.fromString("0193d2b0-0000-7000-8000-000000000001");

    @Test
    void uhiDefaultsToMin10And7DayWindowEndingAtLatestPlusOneSecond() throws Exception {
        Instant latestTs = Instant.parse("2026-12-16T23:50:00Z");
        AtomicReference<Instant> capturedFrom = new AtomicReference<>();
        AtomicReference<Instant> capturedTo = new AtomicReference<>();
        AtomicInteger capturedLimit = new AtomicInteger();

        MartQuery stub = new StubMartQuery() {
            @Override
            public Optional<Instant> findLatestUhiTs(Grain grain) {
                assertThat(grain).isEqualTo(Grain.MIN_10);
                return Optional.of(latestTs);
            }

            @Override
            public List<UhiItem> queryUhi(Grain grain, Instant from, Instant to, int limit) {
                capturedFrom.set(from);
                capturedTo.set(to);
                capturedLimit.set(limit);
                return List.of(new UhiItem(
                        latestTs,
                        grain,
                        20.5,
                        18.0,
                        2.5,
                        "weather_station:Happy Valley",
                        21.4,
                        "weather_station:Ta Kwu Ling",
                        16.9,
                        12,
                        8,
                        RUN_ID,
                        "v1"));
            }
        };

        MockMvc mvc = buildMvc(stub);
        mvc.perform(get("/api/v1/analytics/uhi").param("limit", "99999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grain").value("MIN_10"))
                .andExpect(jsonPath("$.from").value("2026-12-09T23:50:01Z"))
                .andExpect(jsonPath("$.to").value("2026-12-16T23:50:01Z"))
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].uhiDelta").value(2.5));

        assertThat(capturedFrom.get()).isEqualTo(Instant.parse("2026-12-09T23:50:01Z"));
        assertThat(capturedTo.get()).isEqualTo(Instant.parse("2026-12-16T23:50:01Z"));
        assertThat(capturedLimit.get()).isEqualTo(10000);
    }

    @Test
    void uhiEmptyTableFallsBackToClockAndRejectsInvalidParams() throws Exception {
        MockMvc mvc = buildMvc(new StubMartQuery());

        mvc.perform(get("/api/v1/analytics/uhi"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("2026-12-10T04:00:00Z"))
                .andExpect(jsonPath("$.to").value("2026-12-17T04:00:00Z"))
                .andExpect(jsonPath("$.count").value(0));

        mvc.perform(get("/api/v1/analytics/uhi").param("from", "2026-12-16T00:00:00Z"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());

        mvc.perform(get("/api/v1/analytics/uhi")
                        .param("from", "2026-12-16T00:00:00Z")
                        .param("to", "2026-12-16T00:00:00Z"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());

        mvc.perform(get("/api/v1/analytics/uhi").param("grain", "INVALID"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());

        mvc.perform(get("/api/v1/analytics/uhi").param("limit", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void anomaliesForwardsExcludeMountainAndValidatesFilters() throws Exception {
        AtomicBoolean capturedExcludeMountain = new AtomicBoolean(false);
        AtomicInteger capturedLimit = new AtomicInteger();
        UUID eventId = UUID.fromString("0193d2b0-0000-7000-8000-000000000002");

        MartQuery stub = new StubMartQuery() {
            @Override
            public Optional<Instant> findLatestAnomalyTs() {
                return Optional.of(Instant.parse("2026-12-16T12:00:00Z"));
            }

            @Override
            public List<AnomalyItem> queryAnomalies(
                    Instant from,
                    Instant to,
                    String metricId,
                    String detector,
                    String severity,
                    boolean excludeMountain,
                    int limit) {
                capturedExcludeMountain.set(excludeMountain);
                capturedLimit.set(limit);
                return List.of(new AnomalyItem(
                        eventId,
                        "weather.temperature",
                        "weather_station:HK Observatory",
                        Instant.parse("2026-12-16T12:00:00Z"),
                        "temporal_jump",
                        15.2,
                        19.8,
                        -4.6,
                        "critical",
                        Map.of("station_tag", "urban"),
                        RUN_ID,
                        "v1"));
            }
        };

        MockMvc mvc = buildMvc(stub);
        mvc.perform(get("/api/v1/analytics/anomalies")
                        .param("metric", "weather.temperature")
                        .param("detector", "temporal_jump")
                        .param("severity", "critical")
                        .param("excludeMountain", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].detector").value("temporal_jump"))
                .andExpect(jsonPath("$.items[0].details.station_tag").value("urban"));

        assertThat(capturedExcludeMountain.get()).isTrue();
        assertThat(capturedLimit.get()).isEqualTo(200);

        mvc.perform(get("/api/v1/analytics/anomalies").param("detector", "unknown"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());

        mvc.perform(get("/api/v1/analytics/anomalies").param("severity", "fatal"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void dailySummaryRequiresMetricAndSelectsLatestAvailableDay() throws Exception {
        LocalDate latestDay = LocalDate.of(2026, 12, 16);
        LocalDate prevDay = LocalDate.of(2026, 12, 15);
        MartQuery stub = new StubMartQuery() {
            @Override
            public List<LocalDate> findAvailableSummaryDays(String metricId, int maxDays) {
                assertThat(metricId).isEqualTo("weather.temperature");
                assertThat(maxDays).isEqualTo(30);
                return List.of(latestDay, prevDay);
            }

            @Override
            public List<DailySummaryItem> queryDailySummary(String metricId, LocalDate dayHkt, int limit) {
                assertThat(dayHkt).isEqualTo(latestDay);
                assertThat(limit).isEqualTo(200);
                return List.of(new DailySummaryItem(
                        dayHkt,
                        metricId,
                        "weather_station:HK Observatory",
                        144,
                        19.5,
                        16.2,
                        23.1,
                        19.4,
                        null,
                        RUN_ID,
                        "v1"));
            }
        };

        MockMvc mvc = buildMvc(stub);
        mvc.perform(get("/api/v1/analytics/daily-summary").param("metric", "weather.temperature"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metricId").value("weather.temperature"))
                .andExpect(jsonPath("$.dayHkt").value("2026-12-16"))
                .andExpect(jsonPath("$.availableDays[0]").value("2026-12-16"))
                .andExpect(jsonPath("$.availableDays[1]").value("2026-12-15"))
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].stddevVal").doesNotExist());

        mvc.perform(get("/api/v1/analytics/daily-summary"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());

        mvc.perform(get("/api/v1/analytics/daily-summary").param("metric", "   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void runsAppliesDefaultAndMaxLimits() throws Exception {
        AtomicInteger capturedLimit = new AtomicInteger();
        MartQuery stub = new StubMartQuery() {
            @Override
            public List<AnalysisRunItem> queryRuns(int limit) {
                capturedLimit.set(limit);
                return List.of(new AnalysisRunItem(
                        RUN_ID,
                        "all",
                        "v1",
                        Instant.parse("2026-12-10T00:00:00Z"),
                        Instant.parse("2026-12-17T00:00:00Z"),
                        "succeeded",
                        Map.of("observations_read", 67640),
                        Instant.parse("2026-12-17T01:00:00Z"),
                        Instant.parse("2026-12-17T01:00:02Z"),
                        null));
            }
        };

        MockMvc mvc = buildMvc(stub);
        mvc.perform(get("/api/v1/analytics/runs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].status").value("succeeded"))
                .andExpect(jsonPath("$.items[0].summary.observations_read").value(67640));
        assertThat(capturedLimit.get()).isEqualTo(10);

        mvc.perform(get("/api/v1/analytics/runs").param("limit", "100"))
                .andExpect(status().isOk());
        assertThat(capturedLimit.get()).isEqualTo(50);

        mvc.perform(get("/api/v1/analytics/runs").param("limit", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void borderInsightsAppliesDaysDefaultsCapAndValidation() throws Exception {
        AtomicInteger capturedDays = new AtomicInteger();
        MartQuery stub = new StubMartQuery() {
            @Override
            public List<BorderDailyFlowItem> queryBorderDailyFlow(int days) {
                capturedDays.set(days);
                return List.of(new BorderDailyFlowItem(
                        LocalDate.of(2026, 12, 16),
                        "weekday",
                        12,
                        460100L,
                        469811L,
                        -9711L,
                        929911L,
                        600000L,
                        250000L,
                        79911L,
                        915000.5,
                        "control_point:Lo Wu",
                        177863L,
                        20.1,
                        22.8,
                        30.5,
                        10.0,
                        "normal",
                        RUN_ID,
                        "v1.0.0"));
            }

            @Override
            public Map<String, Map<String, Object>> queryBorderSummaries() {
                return Map.of("weekday_vs_weekend_90d", Map.of("weekend_uplift_pct", 18.5));
            }
        };

        MockMvc mvc = buildMvc(stub);
        mvc.perform(get("/api/v1/analytics/border-insights"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days").value(90))
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.daily[0].dayHkt").value("2026-12-16"))
                .andExpect(jsonPath("$.daily[0].totalTraffic").value(929911))
                .andExpect(jsonPath("$.summaries.weekday_vs_weekend_90d.weekend_uplift_pct").value(18.5))
                .andExpect(jsonPath("$.latestRun").doesNotExist());
        assertThat(capturedDays.get()).isEqualTo(90);

        mvc.perform(get("/api/v1/analytics/border-insights").param("days", "9999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days").value(2500));
        assertThat(capturedDays.get()).isEqualTo(2500);

        mvc.perform(get("/api/v1/analytics/border-insights").param("days", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
    }

    private MockMvc buildMvc(MartQuery stub) {
        return MockMvcBuilders.standaloneSetup(
                new AnalyticsController(stub, Clock.fixed(FIXED_NOW, ZoneOffset.UTC))).build();
    }

    private static class StubMartQuery implements MartQuery {

        @Override
        public Optional<Instant> findLatestUhiTs(Grain grain) {
            return Optional.empty();
        }

        @Override
        public List<UhiItem> queryUhi(Grain grain, Instant from, Instant to, int limit) {
            return List.of();
        }

        @Override
        public Optional<Instant> findLatestAnomalyTs() {
            return Optional.empty();
        }

        @Override
        public List<AnomalyItem> queryAnomalies(
                Instant from,
                Instant to,
                String metricId,
                String detector,
                String severity,
                boolean excludeMountain,
                int limit) {
            return List.of();
        }

        @Override
        public List<LocalDate> findAvailableSummaryDays(String metricId, int maxDays) {
            return List.of();
        }

        @Override
        public List<DailySummaryItem> queryDailySummary(String metricId, LocalDate dayHkt, int limit) {
            return List.of();
        }

        @Override
        public List<AnalysisRunItem> queryRuns(int limit) {
            return List.of();
        }

        @Override
        public List<BorderDailyFlowItem> queryBorderDailyFlow(int days) {
            return List.of();
        }

        @Override
        public Map<String, Map<String, Object>> queryBorderSummaries() {
            return Map.of();
        }

        @Override
        public Optional<AnalysisRunItem> findLatestBorderRun() {
            return Optional.empty();
        }
    }
}
