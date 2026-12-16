package hk.citypulse.core.api;

import hk.citypulse.shared.time.Grain;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** 待写入的一条数值型观测记录（幂等键：metricId + entityId + ts + grain）。 */
public record ObservationPoint(
        String metricId,
        String entityId,
        Instant ts,
        Grain grain,
        double value,
        Map<String, String> attrs,
        UUID sourceFileId) {

    public ObservationPoint {
        if (metricId == null || metricId.isBlank()) {
            throw new IllegalArgumentException("metricId 不能为空");
        }
        if (entityId == null || entityId.isBlank()) {
            throw new IllegalArgumentException("entityId 不能为空");
        }
        Objects.requireNonNull(ts, "ts 不能为空");
        Objects.requireNonNull(grain, "grain 不能为空");
        Objects.requireNonNull(sourceFileId, "sourceFileId 不能为空");
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("value 必须为有限数值: " + value);
        }
        attrs = attrs == null ? Map.of() : Map.copyOf(attrs);
    }
}
