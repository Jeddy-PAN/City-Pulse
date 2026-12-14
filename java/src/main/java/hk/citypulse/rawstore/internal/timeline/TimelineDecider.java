package hk.citypulse.rawstore.internal.timeline;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * 版本时间线的落地规则（D03 §4.2）。纯函数：不访问数据库，规则可以逐条单元测试。
 * 不变式 I1 / I2 的论证见 D03 §4.3。
 */
public final class TimelineDecider {

    private TimelineDecider() {
    }

    /**
     * @param t                    内容时间（已截断到微秒）
     * @param h                    change_hash
     * @param previous             first_seen_at ≤ t 的最后一个版本，可为 null
     * @param next                 first_seen_at &gt; t 的第一个版本，可为 null
     * @param otherContentSeenAtT  raw.sighting 里 t 时刻有其他内容的确认
     * @param confirmations        给定版本已确认区间内的确认时间（只在拆分时调用）
     */
    public static TimelineAction decide(Instant t, String h, VersionRow previous, VersionRow next,
                                        boolean otherContentSeenAtT,
                                        Function<VersionRow, List<Instant>> confirmations) {
        VersionRow p = previous;
        if (p != null && !p.changeHash().equals(h)
                && (t.equals(p.firstSeen()) || t.equals(p.lastSeen()) || otherContentSeenAtT)) {
            return new TimelineAction.Conflict(p);
        }
        if (p != null && p.changeHash().equals(h)) {
            return new TimelineAction.Seen(p, t);
        }
        if (p != null && p.firstSeen().isBefore(t) && t.isBefore(p.lastSeen())) {
            List<Instant> c = confirmations.apply(p);
            Instant before = c.stream()
                    .filter(x -> x.isBefore(t) && !x.isBefore(p.firstSeen()))
                    .max(Comparator.naturalOrder())
                    .orElse(p.firstSeen());
            Optional<Instant> after = c.stream()
                    .filter(x -> x.isAfter(t) && !x.isAfter(p.lastSeen()))
                    .min(Comparator.naturalOrder());
            return new TimelineAction.Split(p, t, before, after.orElse(p.lastSeen()), after.isEmpty());
        }
        if (next != null && next.changeHash().equals(h)) {
            return new TimelineAction.Extend(next, t);
        }
        return new TimelineAction.NewVersion(t);
    }
}
