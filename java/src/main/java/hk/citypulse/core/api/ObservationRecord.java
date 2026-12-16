package hk.citypulse.core.api;

import hk.citypulse.shared.time.Grain;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** 查询返回的单条观测记录。 */
public record ObservationRecord(
        String metricId,
        String entityId,
        Instant ts,
        Grain grain,
        double value,
        Map<String, String> attrs,
        UUID sourceFileId) {

    public ObservationRecord {
        attrs = attrs == null ? Map.of() : Map.copyOf(attrs);
    }
}
