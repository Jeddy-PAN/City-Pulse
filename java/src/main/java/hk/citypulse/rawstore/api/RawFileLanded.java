package hk.citypulse.rawstore.api;

import java.time.Instant;
import java.util.UUID;

/** live / refetch 产生新版本；拆分产生的两个版本各发一个（D03 §7）。 */
public record RawFileLanded(
        UUID fileId,
        String resourceId,
        String variant,
        String partitionKey,
        RawMode mode,
        Instant versionTime,
        String sha256) {
}
