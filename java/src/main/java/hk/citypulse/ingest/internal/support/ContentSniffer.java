package hk.citypulse.ingest.internal.support;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** 按内容开头判断类型（D02 §7）。返回 csv / json / xml / html / zip / binary / empty。 */
public final class ContentSniffer {

    private ContentSniffer() {
    }

    public static String sniff(byte[] b) {
        if (b.length >= 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4) {
            return "zip";
        }
        int i = bomLength(b);
        while (i < b.length && (b[i] == ' ' || b[i] == '\t' || b[i] == '\r' || b[i] == '\n')) {
            i++;
        }
        if (i >= b.length) {
            return "empty";
        }
        String head = new String(b, i, Math.min(64, b.length - i), StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        if (head.startsWith("<!doctype html") || head.startsWith("<html")) {
            return "html";
        }
        if (head.startsWith("<")) {
            return "xml";
        }
        if (head.startsWith("{") || head.startsWith("[")) {
            return "json";
        }
        for (int k = 0; k < Math.min(1024, b.length); k++) {
            if (b[k] == 0) {
                return "binary";
            }
        }
        return "csv";
    }

    static int bomLength(byte[] b) {
        return b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF ? 3 : 0;
    }
}
