package hk.citypulse.shared.time;

import java.time.Duration;

/** 时间粒度（D00 §4.4）。MONTH 没有固定时长，duration 为 null。 */
public enum Grain {
    MIN_5(Duration.ofMinutes(5)),
    MIN_10(Duration.ofMinutes(10)),
    HOUR(Duration.ofHours(1)),
    DAY(Duration.ofDays(1)),
    MONTH(null);

    private final Duration duration;

    Grain(Duration duration) {
        this.duration = duration;
    }

    public Duration duration() {
        return duration;
    }
}
