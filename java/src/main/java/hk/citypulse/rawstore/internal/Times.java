package hk.citypulse.rawstore.internal;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

final class Times {

    private Times() {
    }

    /** PostgreSQL timestamptz 只到微秒；先截断，否则"同一时刻"的比较会因精度不同而失效。 */
    static Instant micros(Instant t) {
        return t == null ? null : t.truncatedTo(ChronoUnit.MICROS);
    }
}
