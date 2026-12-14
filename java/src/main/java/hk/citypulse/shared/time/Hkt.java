package hk.citypulse.shared.time;

import java.time.ZoneId;

/** 平台统一时区（D00 §4.3）。 */
public final class Hkt {

    public static final ZoneId ZONE = ZoneId.of("Asia/Hong_Kong");

    private Hkt() {
    }
}
