package hk.citypulse.rawstore.api;

import java.time.Instant;

/** 采集校验不过的正文（D02 §6.1 CONTENT_MISMATCH）。 */
public record QuarantineRequest(
        String resourceId,
        String datasetId,
        String reason,
        String sniffedType,
        byte[] content,
        Instant fetchedAt,
        String requestUrl,
        Integer httpStatus) {
}
