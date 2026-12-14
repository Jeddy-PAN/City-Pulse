package hk.citypulse.rawstore.api;

import java.time.Instant;
import java.util.UUID;

/** 时间线上的一个版本（D03 §5.2 的子集）。 */
public record RawFileView(
        UUID fileId,
        VersionKey key,
        String sha256,
        String changeHash,
        Instant versionTime,
        Instant firstSeenAt,
        Instant lastSeenAt,
        RawMode mode,
        boolean startUncertain,
        UUID derivedFrom) {
}
