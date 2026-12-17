package hk.citypulse.core.internal;

import hk.citypulse.core.api.EntityInfo;
import hk.citypulse.core.api.MetricInfo;
import hk.citypulse.core.api.ObservationPoint;
import hk.citypulse.core.api.ObservationQuery;
import hk.citypulse.core.api.ObservationRecord;
import hk.citypulse.shared.time.Grain;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** core.* 表访问（P02 §1.2）。只有 core 模块读写这些表。 */
@Repository
class CoreRepository {

    private static final int OBSERVATION_BATCH_SIZE = 5_000;

    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private static final String UPSERT_OBSERVATION_SQL = """
            insert into core.observation (metric_id, entity_id, ts, grain, value, attrs, source_file_id)
            values (?, ?, ?, ?, ?, cast(? as jsonb), ?)
            on conflict (metric_id, entity_id, ts, grain) do update set
                value = excluded.value,
                attrs = excluded.attrs,
                source_file_id = excluded.source_file_id,
                updated_at = now()""";

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;
    private final JsonMapper json = new JsonMapper();

    CoreRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    void upsertMetric(MetricInfo m) {
        jdbc.sql("""
                        insert into core.dim_metric (metric_id, dataset_id, resource_id, unit, grain, description)
                        values (:id, :ds, :res, :unit, :grain, :desc)
                        on conflict (metric_id) do update set
                            dataset_id = excluded.dataset_id,
                            resource_id = excluded.resource_id,
                            unit = excluded.unit,
                            grain = excluded.grain,
                            description = coalesce(excluded.description, core.dim_metric.description)""")
                .param("id", m.metricId())
                .param("ds", m.datasetId())
                .param("res", m.resourceId())
                .param("unit", m.unit())
                .param("grain", m.grain().name())
                .param("desc", m.description())
                .update();
    }

    void upsertEntities(Collection<EntityInfo> entities) {
        if (entities.isEmpty()) {
            return;
        }
        // 按 entity_id 去重并排序，保证并发批量 upsert 按一致顺序加行锁，避免 PG 死锁
        Map<String, EntityInfo> unique = new TreeMap<>();
        for (EntityInfo e : entities) {
            unique.putIfAbsent(e.entityId(), e);
        }
        List<EntityInfo> list = List.copyOf(unique.values());
        jdbcTemplate.batchUpdate("""
                insert into core.dim_entity (entity_id, entity_type, name_en, name_tc, district, attrs)
                values (?, ?, ?, ?, ?, cast(? as jsonb))
                on conflict (entity_id) do update set
                    name_en = excluded.name_en,
                    name_tc = coalesce(excluded.name_tc, core.dim_entity.name_tc),
                    district = coalesce(excluded.district, core.dim_entity.district),
                    attrs = core.dim_entity.attrs || excluded.attrs""",
                new BatchPreparedStatementSetter() {
                    @Override
                    public void setValues(PreparedStatement ps, int i) throws SQLException {
                        EntityInfo e = list.get(i);
                        ps.setString(1, e.entityId());
                        ps.setString(2, e.entityType());
                        ps.setString(3, e.nameEn());
                        ps.setString(4, e.nameTc());
                        ps.setString(5, e.district());
                        ps.setString(6, json.writeValueAsString(e.attrs()));
                    }

                    @Override
                    public int getBatchSize() {
                        return list.size();
                    }
                });
    }

    int upsertObservations(List<ObservationPoint> points) {
        if (points.isEmpty()) {
            return 0;
        }
        // 按主键确定性排序并去重，既避免并发锁序死锁，也防止同批内主键重复
        Map<ObsKey, ObservationPoint> ordered = new TreeMap<>();
        for (ObservationPoint p : points) {
            ordered.put(new ObsKey(p.metricId(), p.entityId(), p.ts(), p.grain()), p);
        }
        List<ObservationPoint> unique = List.copyOf(ordered.values());
        int total = unique.size();
        for (int start = 0; start < total; start += OBSERVATION_BATCH_SIZE) {
            int end = Math.min(total, start + OBSERVATION_BATCH_SIZE);
            List<ObservationPoint> slice = unique.subList(start, end);
            jdbcTemplate.batchUpdate(UPSERT_OBSERVATION_SQL, new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement ps, int i) throws SQLException {
                    ObservationPoint p = slice.get(i);
                    ps.setString(1, p.metricId());
                    ps.setString(2, p.entityId());
                    ps.setObject(3, odt(p.ts()));
                    ps.setString(4, p.grain().name());
                    ps.setDouble(5, p.value());
                    ps.setString(6, json.writeValueAsString(p.attrs()));
                    ps.setObject(7, p.sourceFileId());
                }

                @Override
                public int getBatchSize() {
                    return slice.size();
                }
            });
        }
        return total;
    }

    private record ObsKey(String metricId, String entityId, Instant ts, Grain grain)
            implements Comparable<ObsKey> {

        @Override
        public int compareTo(ObsKey o) {
            int c = metricId.compareTo(o.metricId);
            if (c != 0) return c;
            c = entityId.compareTo(o.entityId);
            if (c != 0) return c;
            c = ts.compareTo(o.ts);
            if (c != 0) return c;
            return grain.compareTo(o.grain);
        }
    }

    List<MetricInfo> listMetrics() {
        return jdbc.sql("""
                        select metric_id, dataset_id, resource_id, unit, grain, description
                        from core.dim_metric
                        order by metric_id""")
                .query((rs, i) -> new MetricInfo(
                        rs.getString("metric_id"),
                        rs.getString("dataset_id"),
                        rs.getString("resource_id"),
                        rs.getString("unit"),
                        Grain.valueOf(rs.getString("grain")),
                        rs.getString("description")))
                .list();
    }

    List<EntityInfo> listEntities(String entityType) {
        if (entityType == null || entityType.isBlank()) {
            return jdbc.sql("""
                            select entity_id, entity_type, name_en, name_tc, district, attrs
                            from core.dim_entity
                            order by entity_type, name_en""")
                    .query(this::mapEntity)
                    .list();
        }
        return jdbc.sql("""
                        select entity_id, entity_type, name_en, name_tc, district, attrs
                        from core.dim_entity
                        where entity_type = :type
                        order by name_en""")
                .param("type", entityType)
                .query(this::mapEntity)
                .list();
    }

    List<ObservationRecord> queryObservations(ObservationQuery q) {
        StringBuilder sql = new StringBuilder("""
                select metric_id, entity_id, ts, grain, value, attrs, source_file_id
                from core.observation
                where metric_id = :metric""");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("metric", q.metricId());

        if (!q.entityIds().isEmpty()) {
            sql.append(" and entity_id in (:entities)");
            params.put("entities", q.entityIds());
        }
        if (q.from() != null) {
            sql.append(" and ts >= :from");
            params.put("from", odt(q.from()));
        }
        if (q.to() != null) {
            sql.append(" and ts < :to");
            params.put("to", odt(q.to()));
        }
        if (q.grain() != null) {
            sql.append(" and grain = :grain");
            params.put("grain", q.grain().name());
        }
        sql.append(" order by ts asc, entity_id asc limit :limit");
        params.put("limit", q.limit());

        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            spec = spec.param(entry.getKey(), entry.getValue());
        }
        return spec.query(this::mapObservation).list();
    }

    List<ObservationRecord> latestObservations(String metricId, Grain grain) {
        if (metricId == null || metricId.isBlank()) {
            throw new IllegalArgumentException("metricId 不能为空");
        }
        if (grain == null) {
            return jdbc.sql("""
                            select distinct on (entity_id)
                                   metric_id, entity_id, ts, grain, value, attrs, source_file_id
                            from core.observation
                            where metric_id = :metric
                            order by entity_id asc, ts desc""")
                    .param("metric", metricId)
                    .query(this::mapObservation)
                    .list();
        }
        return jdbc.sql("""
                        select distinct on (entity_id)
                               metric_id, entity_id, ts, grain, value, attrs, source_file_id
                        from core.observation
                        where metric_id = :metric and grain = :grain
                        order by entity_id asc, ts desc""")
                .param("metric", metricId)
                .param("grain", grain.name())
                .query(this::mapObservation)
                .list();
    }

    private EntityInfo mapEntity(ResultSet rs, int rowNum) throws SQLException {
        return new EntityInfo(
                rs.getString("entity_id"),
                rs.getString("entity_type"),
                rs.getString("name_en"),
                rs.getString("name_tc"),
                rs.getString("district"),
                parseAttrs(rs.getString("attrs")));
    }

    private ObservationRecord mapObservation(ResultSet rs, int rowNum) throws SQLException {
        return new ObservationRecord(
                rs.getString("metric_id"),
                rs.getString("entity_id"),
                ts(rs, "ts"),
                Grain.valueOf(rs.getString("grain")),
                rs.getDouble("value"),
                parseAttrs(rs.getString("attrs")),
                rs.getObject("source_file_id", UUID.class));
    }

    private Map<String, String> parseAttrs(String raw) {
        if (raw == null || raw.isBlank() || "{}".equals(raw)) {
            return Map.of();
        }
        return json.readValue(raw, MAP_TYPE);
    }

    private static OffsetDateTime odt(Instant t) {
        return t == null ? null : OffsetDateTime.ofInstant(t, ZoneOffset.UTC);
    }

    private static Instant ts(ResultSet rs, String column) throws SQLException {
        OffsetDateTime o = rs.getObject(column, OffsetDateTime.class);
        return o == null ? null : o.toInstant();
    }
}
