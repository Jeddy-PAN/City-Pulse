package hk.citypulse.ingest.api;

import java.util.UUID;

/** 采集层对外接口（D02 §13）。 */
public interface IngestFacade {

    /** 立即抓取一次：插入一个手动任务（独立的幂等键，不参与网格去重，P01 §2.8.1），返回任务 ID。 */
    UUID runNow(String resourceId);

    /** 解除资源级暂停（RESOURCE_GONE / ACCESS_DENIED 之后），并补一个任务（D02 §6.5）。 */
    void resume(String resourceId);
}
