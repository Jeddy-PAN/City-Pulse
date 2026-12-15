package hk.citypulse.rawstore.internal.layout;

import hk.citypulse.rawstore.api.VersionKey;
import hk.citypulse.rawstore.internal.codec.Codec;
import hk.citypulse.shared.time.Hkt;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 存储 key 布局（D03 §8.2）。key 只给人看，程序一律通过清单表定位。
 * <pre>
 * raw/&lt;dataset&gt;/&lt;resource&gt;/&lt;variant&gt;/dt=YYYY-MM-DD/&lt;HHmmss&gt;_&lt;sha12&gt;.&lt;ext&gt;[.zst]
 * bundles/&lt;dataset&gt;/&lt;resource&gt;/period=&lt;D|M&gt;/&lt;YYYYMMDD&gt;_&lt;sha12&gt;.zip
 * quarantine/&lt;dataset&gt;/&lt;resource&gt;/dt=YYYY-MM-DD/&lt;HHmmss&gt;_&lt;sha12&gt;.&lt;sniffed&gt;.zst
 * </pre>
 */
public final class KeyLayout {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmmss");
    private static final Pattern PARTITION_DATE = Pattern.compile("(?:^|=)(\\d{4}-\\d{2}-\\d{2})$");

    private KeyLayout() {
    }

    public static String raw(String datasetId, VersionKey key, Instant fetchedAt, String sha256, String format, Codec codec) {
        ZonedDateTime local = fetchedAt.atZone(Hkt.ZONE);
        LocalDate dt = partitionDate(key.partitionKey()).orElse(local.toLocalDate());
        return "raw/" + datasetId + "/" + key.resourceId() + "/" + key.variant()
                + "/dt=" + dt + "/" + TIME.format(local) + "_" + sha256.substring(0, 12)
                + "." + ext(format) + codec.suffix();
    }

    public static String bundle(String datasetId, String resourceId, String period, String bundleTimestamp,
                                String sha256) {
        return "bundles/" + datasetId + "/" + resourceId + "/period=" + period + "/" + bundleTimestamp + "_"
                + sha256.substring(0, 12) + ".zip";
    }

    public static String quarantine(String datasetId, String resourceId, Instant fetchedAt, String sha256, String sniffedType) {
        ZonedDateTime local = fetchedAt.atZone(Hkt.ZONE);
        return "quarantine/" + datasetId + "/" + resourceId + "/dt=" + local.toLocalDate()
                + "/" + TIME.format(local) + "_" + sha256.substring(0, 12) + "." + ext(sniffedType) + ".zst";
    }

    /** 分区参数是日期时（如 {@code date=2026-12-10}），dt 用分区日期。 */
    static Optional<LocalDate> partitionDate(String partitionKey) {
        Matcher m = PARTITION_DATE.matcher(partitionKey == null ? "" : partitionKey);
        return m.find() ? Optional.of(LocalDate.parse(m.group(1))) : Optional.empty();
    }

    private static String ext(String format) {
        return format == null || format.isBlank() ? "bin" : format.toLowerCase(Locale.ROOT);
    }
}
