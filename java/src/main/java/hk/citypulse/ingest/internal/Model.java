package hk.citypulse.ingest.internal;

import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.ingest.internal.support.FetchResult;
import hk.citypulse.rawstore.api.VersionKey;
import hk.citypulse.shared.hash.Sha256;
import hk.citypulse.shared.id.Uuid7;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** 采集层内部的数据类型。 */
final class Model {

    private Model() {
    }

    /** 待插入的任务。 */
    record NewTask(UUID taskId, String resourceId, String sourceId, String variant, String mode, String partitionKey,
                   Instant scheduledAt, Instant deadlineAt, String idempotencyKey, Instant nextAttemptAt) {

        /** 定时任务：幂等键由资源和计划时刻决定，与实例无关（P01 §2.8.1）。 */
        static NewTask scheduled(ResourceConfig r, Instant slot, Instant deadline) {
            String v = r.primaryVariant();
            return new NewTask(Uuid7.next(), r.id(), r.sourceId(), v, "live", "", slot, deadline,
                    r.id() + "|" + v + "|live||" + slot, slot);
        }

        /** 手动 / 恢复任务：独立幂等键，不与网格去重。 */
        static NewTask adhoc(String kind, ResourceConfig r, Instant now, Instant deadline) {
            Instant t = Db.micros(now);
            UUID id = Uuid7.next();
            return new NewTask(id, r.id(), r.sourceId(), r.primaryVariant(), "live", "", t, deadline,
                    kind + ":" + id, t);
        }
    }

    /** Tx1 领取到的任务。 */
    record ClaimedTask(UUID taskId, String resourceId, String sourceId, String variant, String mode,
                       String partitionKey, Instant scheduledAt, Instant deadlineAt, String idempotencyKey,
                       int attempts, UUID leaseToken) {

        boolean manual() {
            return idempotencyKey.startsWith("manual:");
        }

        VersionKey versionKey() {
            return new VersionKey(resourceId, variant, partitionKey);
        }
    }

    record Watermark(String etag, String lastModified, String lastChangeHash, Instant lastNewContentAt,
                     Instant lastLiveNewContentAt, Instant lastSuccessAt) {

        static final Watermark EMPTY = new Watermark(null, null, null, null, null, null);
    }

    /** Tx3 收尾时要写的任务状态。 */
    record Completion(UUID taskId, UUID leaseToken, TaskStatus status, String blockedScope, String result,
                      String error, Instant nextAttemptAt) {
    }

    record LogRow(UUID taskId, String resourceId, String sourceId, int attempt, Instant startedAt, Integer durationMs,
                  Integer httpStatus, String result, String landingOutcome, Long bytes, UUID fileId, String error,
                  boolean stale) {
    }

    /** 一次请求的结果（事务外得到，Tx3 写入）。 */
    record Outcome(FetchResult result, Integer httpStatus, String landingOutcome, long bytes, UUID fileId,
                   String error, String etag, String lastModified, String changeHash, Duration retryAfter,
                   Instant fetchedAt) {

        static Outcome failure(FetchResult result, Integer httpStatus, String error, Duration retryAfter) {
            return new Outcome(result, httpStatus, null, 0, null, error, null, null, null, retryAfter, null);
        }
    }

    /** 资源的"关键配置"指纹：变了就自动解除资源级暂停（D02 §6.5）。 */
    static String configKey(ResourceConfig r) {
        return Sha256.hex(r.sourceId() + "|" + r.url() + "|" + r.urlTemplate());
    }
}
