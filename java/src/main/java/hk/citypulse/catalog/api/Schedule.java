package hk.citypulse.catalog.api;

import java.time.Duration;
import java.time.ZoneId;
import java.util.List;

/**
 * 采集计划（D01 §7.2、D02 §5）。{@code every} 和 {@code cron} 二选一。
 * cron 为 Spring 的 6 段格式（秒 分 时 日 月 周）。
 */
public record Schedule(
        Duration every,
        String cron,
        ZoneId zone,
        List<String> partitions,
        boolean stopAfterNewContentDaily) {

    public Schedule {
        partitions = partitions == null ? List.of() : List.copyOf(partitions);
    }

    public boolean isCron() {
        return cron != null;
    }
}
