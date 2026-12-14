package hk.citypulse.rawstore.internal.layout;

import static org.assertj.core.api.Assertions.assertThat;

import hk.citypulse.rawstore.api.VersionKey;
import hk.citypulse.rawstore.internal.codec.Codec;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class KeyLayoutTests {

    static final String SHA = "3f9a1c0b2e7d" + "0".repeat(52);

    @Test
    void dateAndTimeAreInHongKongTime() {
        // 17:30Z = 次日 01:30 HKT
        String key = KeyLayout.raw("hko.regional_weather", VersionKey.of("hko.regional_weather.temperature"),
                Instant.parse("2026-12-11T17:30:05Z"), SHA, "csv", Codec.ZSTD);

        assertThat(key).isEqualTo("raw/hko.regional_weather/hko.regional_weather.temperature/default"
                + "/dt=2026-12-12/013005_3f9a1c0b2e7d.csv.zst");
    }

    @Test
    void datePartitionOverridesFetchDate() {
        String key = KeyLayout.raw("aahk.flight", new VersionKey("aahk.flight.passenger_arrival", null, "date=2026-12-10"),
                Instant.parse("2026-12-13T22:00:00Z"), SHA, "json", Codec.ZSTD);

        assertThat(key).contains("/dt=2026-12-10/");
    }

    @Test
    void partitionDateParsing() {
        assertThat(KeyLayout.partitionDate("date=2026-12-10")).contains(LocalDate.of(2026, 12, 10));
        assertThat(KeyLayout.partitionDate("2026-12-10")).contains(LocalDate.of(2026, 12, 10));
        assertThat(KeyLayout.partitionDate("")).isEmpty();
        assertThat(KeyLayout.partitionDate("20230701")).isEmpty();
    }

    @Test
    void uncompressedFormatsHaveNoSuffix() {
        String key = KeyLayout.raw("d.s", VersionKey.of("d.s.r"), Instant.parse("2026-12-11T02:00:00Z"), SHA, "zip", Codec.NONE);

        assertThat(key).endsWith(".zip");
    }
}
