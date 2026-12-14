package hk.citypulse.rawstore.api;

import java.util.UUID;

/**
 * 内容被隔离（D03 §7）。{@code stage = ingest}：采集校验不过，refId 指 raw.quarantine；
 * {@code stage = timeline}：同刻冲突，refId 指 raw.file(conflict = true)。
 */
public record RawFileQuarantined(String stage, String reason, UUID refId, String resourceId, String sniffedType) {
}
