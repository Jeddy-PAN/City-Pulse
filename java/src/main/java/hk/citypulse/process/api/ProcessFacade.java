package hk.citypulse.process.api;

import java.time.Instant;
import java.util.UUID;

/** 处理层对外门面（P02 §2.5）：支持单文件重跑与按资源时间范围补跑。 */
public interface ProcessFacade {

    FileProcessResult processFile(UUID fileId);

    ResourceProcessReport processResource(String resourceId, Instant from, Instant to, boolean force);
}
