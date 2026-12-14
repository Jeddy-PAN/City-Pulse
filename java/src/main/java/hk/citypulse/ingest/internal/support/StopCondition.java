package hk.citypulse.ingest.internal.support;

import java.time.Instant;
import java.time.ZoneId;

/** {@code stop_after_new_content: daily}：按资源时区的日期判断"今天已经拿到新内容"（RV03 #1.3）。 */
public final class StopCondition {

    private StopCondition() {
    }

    public static boolean satisfiedToday(Instant lastLiveNewContentAt, Instant now, ZoneId zone) {
        return lastLiveNewContentAt != null
                && lastLiveNewContentAt.atZone(zone).toLocalDate().equals(now.atZone(zone).toLocalDate());
    }
}
