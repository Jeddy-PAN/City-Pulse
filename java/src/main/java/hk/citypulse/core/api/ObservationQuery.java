package hk.citypulse.core.api;

import hk.citypulse.shared.time.Grain;
import java.time.Instant;
import java.util.List;

/**
 * 单指标时序查询条件。
 * <p>
 * 时间窗口采用半开区间 {@code [from, to)}（含 {@code from}，不含 {@code to}）；
 * {@code entityIds} 为空表示不限实体；{@code from}、{@code to}、{@code grain} 为 null 时不做对应过滤。
 */
public record ObservationQuery(
        String metricId,
        List<String> entityIds,
        Instant from,
        Instant to,
        Grain grain,
        int limit) {

    public static final int DEFAULT_LIMIT = 2_000;
    public static final int MAX_LIMIT = 10_000;

    public ObservationQuery {
        if (metricId == null || metricId.isBlank()) {
            throw new IllegalArgumentException("metricId 不能为空");
        }
        entityIds = entityIds == null ? List.of() : List.copyOf(entityIds);
        if (limit <= 0) {
            limit = DEFAULT_LIMIT;
        } else if (limit > MAX_LIMIT) {
            limit = MAX_LIMIT;
        }
    }
}
