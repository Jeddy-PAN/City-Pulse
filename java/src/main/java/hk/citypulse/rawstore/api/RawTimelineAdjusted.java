package hk.citypulse.rawstore.api;

import java.time.Instant;

/** land() 触发了向前延伸或拆分，[affectedFrom, affectedTo] 内的有效区间变了（D03 §7）。 */
public record RawTimelineAdjusted(
        String resourceId,
        String variant,
        String partitionKey,
        Kind kind,
        Instant affectedFrom,
        Instant affectedTo) {

    public enum Kind { EXTENDED, SPLIT }
}
