package hk.citypulse.process.api;

/** 单个资源批量补跑处理报告。 */
public record ResourceProcessReport(
        String resourceId,
        int totalFiles,
        int succeeded,
        int skipped,
        int failed,
        int totalRowsRead,
        int totalRowsWritten) {
}
