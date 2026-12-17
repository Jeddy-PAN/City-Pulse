package hk.citypulse.process.api;

import java.util.UUID;

/** 单个原始文件的处理结果。 */
public record FileProcessResult(
        UUID fileId,
        String resourceId,
        String variant,
        ProcessStatus status,
        int rowsRead,
        int rowsWritten,
        String message,
        int durationMs) {
}
