package hk.citypulse.rawstore.internal.timeline;

import java.time.Instant;
import java.util.UUID;

/** 时间线判断需要的版本信息。 */
public record VersionRow(UUID fileId, String changeHash, Instant firstSeen, Instant lastSeen) {
}
