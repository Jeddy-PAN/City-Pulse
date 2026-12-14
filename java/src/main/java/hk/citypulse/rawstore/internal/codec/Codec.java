package hk.citypulse.rawstore.internal.codec;

import com.github.luben.zstd.Zstd;
import java.util.Locale;
import java.util.Set;

/** 存储编码（D03 §8.3）。sha256 始终按编码前的字节计算。 */
public enum Codec {
    ZSTD, NONE;

    private static final Set<String> TEXT_FORMATS = Set.of("csv", "json", "xml", "geojson", "txt", "html");
    private static final int LEVEL = 3;

    /** 文本类压缩；zip / xlsx / pdf 等本身已压缩，原样保存。 */
    public static Codec forFormat(String format) {
        return format != null && TEXT_FORMATS.contains(format.toLowerCase(Locale.ROOT)) ? ZSTD : NONE;
    }

    public static Codec fromDb(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }

    public String dbValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    public String suffix() {
        return this == ZSTD ? ".zst" : "";
    }

    public byte[] encode(byte[] raw) {
        return this == ZSTD ? Zstd.compress(raw, LEVEL) : raw;
    }

    public byte[] decode(byte[] stored, long originalSize) {
        return this == ZSTD ? Zstd.decompress(stored, Math.toIntExact(originalSize)) : stored;
    }
}
