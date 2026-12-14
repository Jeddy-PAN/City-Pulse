package hk.citypulse.rawstore.internal.timeline;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** D03 §4.2 的 5 条规则逐条验证，以及 RV02 的两个反例。不需要 Docker。 */
class TimelineDeciderTests {

    static final Instant T0 = Instant.parse("2026-12-11T02:00:00Z");

    static Instant at(int minute) {
        return T0.plus(Duration.ofMinutes(minute));
    }

    static VersionRow v(String hash, int first, int last) {
        return new VersionRow(UUID.randomUUID(), hash, at(first), at(last));
    }

    static TimelineAction decide(int t, String h, VersionRow prev, VersionRow next, boolean otherAtT, List<Integer> confirmations) {
        List<Instant> c = confirmations.stream().map(TimelineDeciderTests::at).toList();
        return TimelineDecider.decide(at(t), h, prev, next, otherAtT, p -> c);
    }

    static TimelineAction decide(int t, String h, VersionRow prev, VersionRow next) {
        return decide(t, h, prev, next, false, List.of());
    }

    // ---------------------------------------------------------------- 规则 4 新版本

    @Test
    void emptyTimelineCreatesVersion() {
        assertThat(decide(10, "A", null, null)).isEqualTo(new TimelineAction.NewVersion(at(10)));
    }

    @Test
    void differentContentAfterPreviousCreatesVersion() {
        assertThat(decide(20, "B", v("A", 0, 10), null)).isInstanceOf(TimelineAction.NewVersion.class);
    }

    @Test
    void differentFromBothNeighboursCreatesVersion() {
        assertThat(decide(20, "C", v("A", 0, 10), v("B", 30, 30))).isInstanceOf(TimelineAction.NewVersion.class);
    }

    // ---------------------------------------------------------------- 规则 1 看到

    @Test
    void sameContentAsPreviousIsSeen() {
        VersionRow p = v("A", 0, 10);
        assertThat(decide(20, "A", p, null)).isEqualTo(new TimelineAction.Seen(p, at(20)));
    }

    @Test
    void sameContentInsideConfirmedIntervalIsSeen() {
        VersionRow p = v("A", 0, 30);
        assertThat(decide(10, "A", p, null)).isEqualTo(new TimelineAction.Seen(p, at(10)));
    }

    // ---------------------------------------------------------------- 规则 3 向前延伸

    @Test
    void sameContentAsNextExtendsBackwards() {
        VersionRow n = v("A", 10, 20);
        assertThat(decide(8, "A", null, n)).isEqualTo(new TimelineAction.Extend(n, at(8)));
    }

    @Test
    void extendAfterDifferentPrevious() {
        VersionRow n = v("B", 19, 19);
        assertThat(decide(18, "B", v("A", 9, 9), n)).isEqualTo(new TimelineAction.Extend(n, at(18)));
    }

    // ---------------------------------------------------------------- 规则 2 拆分

    @Test
    void differentContentInsideConfirmedIntervalSplits() {
        VersionRow p = v("A", 0, 40);
        TimelineAction a = decide(15, "B", p, null, false, List.of(0, 10, 20, 30, 40));
        assertThat(a).isEqualTo(new TimelineAction.Split(p, at(15), at(10), at(20), false));
    }

    @Test
    void splitWithoutConfirmationsFallsBackToEndpoints() {
        VersionRow p = v("A", 0, 40);
        TimelineAction a = decide(15, "B", p, null, false, List.of());
        assertThat(a).isEqualTo(new TimelineAction.Split(p, at(15), at(0), at(40), true));
    }

    @Test
    void splitIgnoresConfirmationsOutsideInterval() {
        VersionRow p = v("A", 10, 40);
        TimelineAction a = decide(15, "B", p, null, false, List.of(5, 10, 45));
        assertThat(a).isEqualTo(new TimelineAction.Split(p, at(15), at(10), at(40), true));
    }

    // ---------------------------------------------------------------- 规则 0 同刻冲突

    @Test
    void differentContentAtPreviousStartIsConflict() {
        VersionRow p = v("A", 10, 20);
        assertThat(decide(10, "B", p, null)).isEqualTo(new TimelineAction.Conflict(p));
    }

    @Test
    void differentContentAtPreviousEndIsConflict() {
        // RV02 #1.2：t == p.last_seen_at 且内容不同，旧规则会新建版本、两个区间相接
        VersionRow p = v("A", 9, 29);
        assertThat(decide(29, "B", p, null)).isEqualTo(new TimelineAction.Conflict(p));
    }

    @Test
    void rv02Counterexample1IsConflictNotExtend() {
        // RV02 #1.1：v0(10:08,B) → v1(10:09,A) → v2(10:19,B)，再落 (10:09,B)；旧规则会把 v2 延伸到和 v1 同刻
        VersionRow v1 = v("A", 9, 9);
        VersionRow v2 = v("B", 19, 19);
        assertThat(decide(9, "B", v1, v2)).isEqualTo(new TimelineAction.Conflict(v1));
    }

    @Test
    void otherContentConfirmedAtSameInstantIsConflict() {
        VersionRow p = v("A", 0, 20);
        assertThat(decide(10, "B", p, null, true, List.of(0, 10, 20))).isEqualTo(new TimelineAction.Conflict(p));
    }
}
