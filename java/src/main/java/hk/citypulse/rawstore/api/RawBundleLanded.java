package hk.citypulse.rawstore.api;

import java.time.Instant;
import java.util.UUID;

/**
 * 一个存档包落地完成（D03 §7）。包内的新版本、向前延伸、拆分不再逐个发事件；
 * 处理层用 {@link RawStore#forEachNewMember} 顺序读取新版本，并按受影响区间重读时间线。
 */
public record RawBundleLanded(
        UUID bundleId,
        String resourceId,
        String variant,
        String partitionKey,
        String period,
        String bundleTimestamp,
        BundleCounts counts,
        Instant timeFrom,
        Instant timeTo,
        Instant affectedFrom,
        Instant affectedTo) {
}
