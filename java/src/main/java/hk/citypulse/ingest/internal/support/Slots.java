package hk.citypulse.ingest.internal.support;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.scheduling.support.CronExpression;

/**
 * 计划时刻（P01 §2.8.1）。计划时刻只由配置和时间决定、与实例无关，所以多实例同时生成任务时幂等键相同，
 * 由唯一约束去重。
 */
public final class Slots {

    private Slots() {
    }

    /**
     * {@code every} 资源当前所在的网格点：{@code floor((now − offset) / every) × every}。
     * 调度循环每次都插入当前格子（已存在则跳过），所以提前或延后几毫秒唤醒都不会漏格或重复。
     * every 已由 catalog 校验能整除 1 小时，网格与时区无关。
     */
    public static Instant everySlot(Instant now, Duration every, Duration offset) {
        long e = every.toMillis();
        long t = now.minus(offset).toEpochMilli();
        return Instant.ofEpochMilli(Math.floorDiv(t, e) * e);
    }

    /** {@code (now − lookback, now]} 内的 cron 时刻（按资源时区）。 */
    public static List<Instant> cronSlots(CronExpression cron, ZoneId zone, Instant now, Duration lookback) {
        List<Instant> out = new ArrayList<>();
        ZonedDateTime from = now.minus(lookback).atZone(zone);
        while (true) {
            ZonedDateTime next = cron.next(from);
            if (next == null || next.toInstant().isAfter(now)) {
                return out;
            }
            out.add(next.toInstant());
            from = next;
        }
    }

    /** cron 资源的截止时间 = 下一个 cron 时刻（D02 §6.2）。 */
    public static Instant cronNext(CronExpression cron, ZoneId zone, Instant t) {
        ZonedDateTime next = cron.next(t.atZone(zone));
        return next == null ? null : next.toInstant();
    }
}
