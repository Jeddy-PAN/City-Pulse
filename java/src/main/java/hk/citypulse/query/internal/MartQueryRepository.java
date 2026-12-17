package hk.citypulse.query.internal;

import hk.citypulse.shared.time.Grain;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** mart.* 只读查询仓储（P05 §2.1），所有 timestamptz 均以 UTC OffsetDateTime 绑定。 */
@Repository
class MartQueryRepository implements MartQuery {

    private static final TypeReference<Map<String, Object>> JSON_MAP_TYPE = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final ObjectMapper json = JsonMapper.builder().build();

    MartQueryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Instant> findLatestUhiTs(Grain grain) {
        return jdbc.sql("""
                        select max(ts) as max_ts
                        from mart.urban_heat_island
                        where grain = :grain""")
                .param("grain", grain.name())
                .query((rs, rowNum) -> readInstant(rs, "max_ts"))
                .optional()
                .filter(java.util.Objects::nonNull);
    }

    @Override
    public List<UhiItem> queryUhi(Grain grain, Instant from, Instant to, int limit) {
        return jdbc.sql("""
                        select ts, grain, urban_mean, rural_mean, uhi_delta,
                               hottest_entity_id, hottest_val, coolest_entity_id, coolest_val,
                               urban_count, rural_count, run_id, algo_version
                        from mart.urban_heat_island
                        where grain = :grain
                          and ts >= :from
                          and ts < :to
                        order by ts asc
                        limit :limit""")
                .param("grain", grain.name())
                .param("from", toUtc(from))
                .param("to", toUtc(to))
                .param("limit", limit)
                .query((rs, rowNum) -> new UhiItem(
                        readInstant(rs, "ts"),
                        Grain.valueOf(rs.getString("grain")),
                        rs.getDouble("urban_mean"),
                        rs.getDouble("rural_mean"),
                        rs.getDouble("uhi_delta"),
                        rs.getString("hottest_entity_id"),
                        rs.getDouble("hottest_val"),
                        rs.getString("coolest_entity_id"),
                        rs.getDouble("coolest_val"),
                        rs.getInt("urban_count"),
                        rs.getInt("rural_count"),
                        rs.getObject("run_id", UUID.class),
                        rs.getString("algo_version")))
                .list();
    }

    @Override
    public Optional<Instant> findLatestAnomalyTs() {
        return jdbc.sql("""
                        select max(ts) as max_ts
                        from mart.anomaly_event""")
                .query((rs, rowNum) -> readInstant(rs, "max_ts"))
                .optional()
                .filter(java.util.Objects::nonNull);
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
        StringBuilder sql = new StringBuilder("""
                select event_id, metric_id, entity_id, ts, detector,
                       observed_val, baseline_val, z_score, severity, details, run_id, algo_version
                from mart.anomaly_event
                where ts >= :from
                  and ts < :to""");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("from", toUtc(from));
        params.put("to", toUtc(to));
        if (metricId != null) {
            sql.append("\n  and metric_id = :metricId");
            params.put("metricId", metricId);
        }
        if (detector != null) {
            sql.append("\n  and detector = :detector");
            params.put("detector", detector);
        }
        if (severity != null) {
            sql.append("\n  and severity = :severity");
            params.put("severity", severity);
        }
        if (excludeMountain) {
            sql.append("\n  and coalesce(details->>'station_tag', '') <> 'mountain'");
        }
        sql.append("\norder by ts desc, abs(z_score) desc\nlimit :limit");
        params.put("limit", limit);

        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new AnomalyItem(
                        rs.getObject("event_id", UUID.class),
                        rs.getString("metric_id"),
                        rs.getString("entity_id"),
                        readInstant(rs, "ts"),
                        rs.getString("detector"),
                        rs.getDouble("observed_val"),
                        rs.getDouble("baseline_val"),
                        rs.getDouble("z_score"),
                        rs.getString("severity"),
                        parseJsonMap(rs.getString("details")),
                        rs.getObject("run_id", UUID.class),
                        rs.getString("algo_version")))
                .list();
    }

    @Override
    public List<LocalDate> findAvailableSummaryDays(String metricId, int maxDays) {
        return jdbc.sql("""
                        select distinct day_hkt
                        from mart.station_daily_summary
                        where metric_id = :metricId
                        order by day_hkt desc
                        limit :maxDays""")
                .param("metricId", metricId)
                .param("maxDays", maxDays)
                .query((rs, rowNum) -> rs.getObject("day_hkt", LocalDate.class))
                .list();
    }

    @Override
    public List<DailySummaryItem> queryDailySummary(String metricId, LocalDate dayHkt, int limit) {
        return jdbc.sql("""
                        select day_hkt, metric_id, entity_id, sample_count,
                               mean_val, min_val, max_val, p50_val, stddev_val,
                               run_id, algo_version
                        from mart.station_daily_summary
                        where metric_id = :metricId
                          and day_hkt = :dayHkt
                        order by mean_val desc, entity_id asc
                        limit :limit""")
                .param("metricId", metricId)
                .param("dayHkt", dayHkt)
                .param("limit", limit)
                .query((rs, rowNum) -> new DailySummaryItem(
                        rs.getObject("day_hkt", LocalDate.class),
                        rs.getString("metric_id"),
                        rs.getString("entity_id"),
                        rs.getInt("sample_count"),
                        rs.getDouble("mean_val"),
                        rs.getDouble("min_val"),
                        rs.getDouble("max_val"),
                        rs.getDouble("p50_val"),
                        rs.getObject("stddev_val", Double.class),
                        rs.getObject("run_id", UUID.class),
                        rs.getString("algo_version")))
                .list();
    }

    @Override
    public List<AnalysisRunItem> queryRuns(int limit) {
        return jdbc.sql("""
                        select run_id, job_name, algo_version, window_from, window_to,
                               status, summary, started_at, finished_at, error_message
                        from mart.analysis_run
                        order by started_at desc
                        limit :limit""")
                .param("limit", limit)
                .query((rs, rowNum) -> mapAnalysisRun(rs))
                .list();
    }

    @Override
    public List<BorderDailyFlowItem> queryBorderDailyFlow(int days) {
        return jdbc.sql("""
                        select day_hkt, day_type, active_ports,
                               arrival_total, departure_total, net_flow, total_traffic,
                               hk_residents_total, mainland_visitors_total, other_visitors_total,
                               rolling_7d_total, top_port_entity_id, top_port_total,
                               weather_mean_temp, weather_max_temp, weather_max_gust, weather_min_visibility,
                               weather_flag, run_id, algo_version
                        from (
                            select day_hkt, day_type, active_ports,
                                   arrival_total, departure_total, net_flow, total_traffic,
                                   hk_residents_total, mainland_visitors_total, other_visitors_total,
                                   rolling_7d_total, top_port_entity_id, top_port_total,
                                   weather_mean_temp, weather_max_temp, weather_max_gust, weather_min_visibility,
                                   weather_flag, run_id, algo_version
                            from mart.border_daily_flow
                            order by day_hkt desc
                            limit :days
                        ) recent
                        order by day_hkt asc""")
                .param("days", days)
                .query((rs, rowNum) -> new BorderDailyFlowItem(
                        rs.getObject("day_hkt", LocalDate.class),
                        rs.getString("day_type"),
                        rs.getInt("active_ports"),
                        rs.getLong("arrival_total"),
                        rs.getLong("departure_total"),
                        rs.getLong("net_flow"),
                        rs.getLong("total_traffic"),
                        rs.getLong("hk_residents_total"),
                        rs.getLong("mainland_visitors_total"),
                        rs.getLong("other_visitors_total"),
                        rs.getObject("rolling_7d_total", Double.class),
                        rs.getString("top_port_entity_id"),
                        rs.getLong("top_port_total"),
                        rs.getObject("weather_mean_temp", Double.class),
                        rs.getObject("weather_max_temp", Double.class),
                        rs.getObject("weather_max_gust", Double.class),
                        rs.getObject("weather_min_visibility", Double.class),
                        rs.getString("weather_flag"),
                        rs.getObject("run_id", UUID.class),
                        rs.getString("algo_version")))
                .list();
    }

    @Override
    public Map<String, Map<String, Object>> queryBorderSummaries() {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        jdbc.sql("""
                        select summary_key, payload
                        from mart.border_summary_metric
                        order by summary_key asc""")
                .query(rs -> {
                    result.put(rs.getString("summary_key"), parseJsonMap(rs.getString("payload")));
                });
        return result;
    }

    @Override
    public Optional<AnalysisRunItem> findLatestBorderRun() {
        return jdbc.sql("""
                        select run_id, job_name, algo_version, window_from, window_to,
                               status, summary, started_at, finished_at, error_message
                        from mart.analysis_run
                        where (job_name = 'all' or job_name like '%border_flow%')
                          and status = 'succeeded'
                        order by started_at desc
                        limit 1""")
                .query((rs, rowNum) -> mapAnalysisRun(rs))
                .optional();
    }

    private AnalysisRunItem mapAnalysisRun(ResultSet rs) throws SQLException {
        return new AnalysisRunItem(
                rs.getObject("run_id", UUID.class),
                rs.getString("job_name"),
                rs.getString("algo_version"),
                readInstant(rs, "window_from"),
                readInstant(rs, "window_to"),
                rs.getString("status"),
                parseJsonMap(rs.getString("summary")),
                readInstant(rs, "started_at"),
                readInstant(rs, "finished_at"),
                rs.getString("error_message"));
    }

    private Map<String, Object> parseJsonMap(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        return json.readValue(raw, JSON_MAP_TYPE);
    }

    private static OffsetDateTime toUtc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant readInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime odt = rs.getObject(column, OffsetDateTime.class);
        return odt == null ? null : odt.toInstant();
    }
}
