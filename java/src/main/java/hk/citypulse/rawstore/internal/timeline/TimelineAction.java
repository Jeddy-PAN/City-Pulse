package hk.citypulse.rawstore.internal.timeline;

import java.time.Instant;

/** {@link TimelineDecider} 的输出：对时间线要做的动作（D03 §4.2）。 */
public sealed interface TimelineAction {

    /** 规则 0：同刻冲突，不进时间线。 */
    record Conflict(VersionRow previous) implements TimelineAction {
    }

    /** 规则 1：看到，{@code previous.lastSeen = max(previous.lastSeen, at)}。 */
    record Seen(VersionRow previous, Instant at) implements TimelineAction {
    }

    /**
     * 规则 2：拆分（D03 §4.5）。previous 截断到 truncatedLastSeen；新版本 [at, at]；
     * previous 的内容在 [resumedFirstSeen, 原 lastSeen] 重建为一个新版本。
     */
    record Split(VersionRow previous, Instant at, Instant truncatedLastSeen, Instant resumedFirstSeen,
                 boolean resumedStartUncertain) implements TimelineAction {
    }

    /** 规则 3：向前延伸，{@code next.firstSeen = at}。 */
    record Extend(VersionRow next, Instant at) implements TimelineAction {
    }

    /** 规则 4：新版本 [at, at]。 */
    record NewVersion(Instant at) implements TimelineAction {
    }
}
