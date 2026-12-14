package hk.citypulse.ingest.internal.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.support.CronExpression;

class SlotsTests {

    static final Duration TEN = Duration.ofMinutes(10);
    static final ZoneId HKT = ZoneId.of("Asia/Hong_Kong");

    @Test
    void everySlotAroundGridPoint() {
        Instant grid = Instant.parse("2026-12-14T02:00:00Z");

        assertThat(Slots.everySlot(grid.minusMillis(1), TEN, Duration.ZERO)).isEqualTo(grid.minus(TEN));
        assertThat(Slots.everySlot(grid, TEN, Duration.ZERO)).isEqualTo(grid);
        assertThat(Slots.everySlot(grid.plusMillis(1), TEN, Duration.ZERO)).isEqualTo(grid);
        assertThat(Slots.everySlot(grid.plus(TEN).minusMillis(1), TEN, Duration.ZERO)).isEqualTo(grid);
    }

    @Test
    void everySlotWithOffset() {
        Instant grid = Instant.parse("2026-12-14T02:00:00Z");
        Duration offset = Duration.ofSeconds(30);

        assertThat(Slots.everySlot(grid.plusSeconds(29), TEN, offset)).isEqualTo(grid.minus(TEN));
        assertThat(Slots.everySlot(grid.plusSeconds(30), TEN, offset)).isEqualTo(grid);
    }

    /** 调度循环每次插入"当前格子"：提前几毫秒唤醒只会重复插入上一格（被唯一约束跳过），下一次 tick 补上本格。 */
    @Test
    void ticksNeverSkipAGrid() {
        Instant start = Instant.parse("2026-12-14T01:59:59.995Z");
        java.util.Set<Instant> slots = new java.util.TreeSet<>();
        for (int i = 0; i < 24 * 60 * 12; i++) {           // 一天，每 5 秒一次
            slots.add(Slots.everySlot(start.plusSeconds(5L * i), TEN, Duration.ZERO));
        }
        assertThat(slots).hasSize(24 * 6 + 1);
    }

    @Test
    void cronSlotsInLookbackWindow() {
        CronExpression cron = CronExpression.parse("0 30 9-12 * * *");
        Instant at0930 = Instant.parse("2026-12-14T01:30:00Z");      // 09:30 HKT

        assertThat(Slots.cronSlots(cron, HKT, at0930.minusMillis(1), Duration.ofMinutes(2))).isEmpty();
        assertThat(Slots.cronSlots(cron, HKT, at0930, Duration.ofMinutes(2))).containsExactly(at0930);
        assertThat(Slots.cronSlots(cron, HKT, at0930.plusSeconds(119), Duration.ofMinutes(2))).containsExactly(at0930);
        assertThat(Slots.cronSlots(cron, HKT, at0930.plusSeconds(120), Duration.ofMinutes(2))).isEmpty();
    }

    @Test
    void cronDeadlineIsNextFire() {
        CronExpression cron = CronExpression.parse("0 30 9-12 * * *");

        assertThat(Slots.cronNext(cron, HKT, Instant.parse("2026-12-14T01:30:00Z")))
                .isEqualTo(Instant.parse("2026-12-14T02:30:00Z"));
        assertThat(Slots.cronNext(cron, HKT, Instant.parse("2026-12-14T04:30:00Z")))   // 12:30 → 次日 09:30
                .isEqualTo(Instant.parse("2026-12-15T01:30:00Z"));
    }
}
