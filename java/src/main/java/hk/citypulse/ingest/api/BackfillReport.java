package hk.citypulse.ingest.api;

import java.time.LocalDate;
import java.util.List;

/**
 * 一次存档补数的结果（D02 §9.4）。
 *
 * @param packages  这次下载并落地的包数
 * @param skipped   已经完成过、这次跳过的包数
 * @param emptyDays 存档里没有版本的天数
 * @param failures  失败的天或包及原因（其余部分照常完成，重跑时已完成的包会跳过）
 */
public record BackfillReport(
        String resourceId,
        LocalDate from,
        LocalDate to,
        int packages,
        int skipped,
        int emptyDays,
        int newVersions,
        int extended,
        int split,
        int conflict,
        int seen,
        int invalid,
        List<String> failures) {

    public BackfillReport {
        failures = List.copyOf(failures);
    }
}
