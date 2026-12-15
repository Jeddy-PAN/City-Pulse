package hk.citypulse.ingest.api;

import java.time.LocalDate;
import java.util.UUID;

/** 采集层对外接口（D02 §13）。 */
public interface IngestFacade {

    /** 立即抓取一次：插入一个手动任务（独立的幂等键，不参与网格去重，P01 §2.8.1），返回任务 ID。 */
    UUID runNow(String resourceId);

    /** 解除资源级暂停（RESOURCE_GONE / ACCESS_DENIED 之后），并补一个任务（D02 §6.5）。 */
    void resume(String resourceId);

    /**
     * 补存档（D02 §9）：按天查版本列表，下载其中的日包 / 月包交给原始层落地。同步执行；
     * 已完成的包跳过，可以重复调用。{@code to} 必须早于今天（HKT），今天的日包还不完整。
     */
    BackfillReport backfill(String resourceId, LocalDate from, LocalDate to);
}
