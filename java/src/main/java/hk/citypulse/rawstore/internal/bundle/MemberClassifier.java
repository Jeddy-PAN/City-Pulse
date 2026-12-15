package hk.citypulse.rawstore.internal.bundle;

import hk.citypulse.shared.time.Hkt;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 存档包成员分类（D03 §6.2）。纯函数。
 * <pre>
 * 目录条目（以 / 结尾）                         → 跳过（返回 null）
 * YYYYMMDD-HHmm-&lt;期望的原文件名&gt;               → DATA，archived_at 按 HKT 解析
 * YYYYMMDD-HHmm-data-dictionary.pdf            → DICTIONARY
 * YYYY-MM-DD-data-dictionary.pdf（早期月包）     → DICTIONARY
 * 其他                                         → UNKNOWN
 * </pre>
 */
public final class MemberClassifier {

    public enum Kind { DATA, DICTIONARY, UNKNOWN }

    /** @param archivedAt DATA 为存档时间；DICTIONARY 为字典日期 00:00 HKT；UNKNOWN 为 null */
    public record Member(String path, Kind kind, Instant archivedAt) {
    }

    /** 数据成员的处理顺序：包内条目本身不按时间排序（D03 §6.1）。 */
    public static final Comparator<Member> ORDER =
            Comparator.comparing(Member::archivedAt).thenComparing(Member::path);

    private static final Pattern STAMPED = Pattern.compile("^(\\d{8}-\\d{4})-(.+)$");
    private static final Pattern DATED_DICTIONARY = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})-data-dictionary\\.pdf$");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");
    private static final String DICTIONARY = "data-dictionary.pdf";

    private MemberClassifier() {
    }

    public static Member classify(String path, Set<String> expectedFilenames) {
        if (path.endsWith("/")) {
            return null;
        }
        String name = path.substring(path.lastIndexOf('/') + 1);
        Matcher m = STAMPED.matcher(name);
        if (m.matches()) {
            Instant at = parseStamp(m.group(1));
            if (at != null && expectedFilenames.contains(m.group(2))) {
                return new Member(path, Kind.DATA, at);
            }
            if (at != null && DICTIONARY.equals(m.group(2))) {
                return new Member(path, Kind.DICTIONARY, at);
            }
        }
        Matcher d = DATED_DICTIONARY.matcher(name);
        if (d.matches()) {
            try {
                return new Member(path, Kind.DICTIONARY, LocalDate.parse(d.group(1)).atStartOfDay(Hkt.ZONE).toInstant());
            } catch (DateTimeParseException e) {
                // 落到 UNKNOWN
            }
        }
        return new Member(path, Kind.UNKNOWN, null);
    }

    private static Instant parseStamp(String s) {
        try {
            return LocalDateTime.parse(s, STAMP).atZone(Hkt.ZONE).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
