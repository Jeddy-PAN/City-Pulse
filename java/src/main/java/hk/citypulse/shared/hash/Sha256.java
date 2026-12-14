package hk.citypulse.shared.hash;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** SHA-256 工具。 */
public final class Sha256 {

    private Sha256() {
    }

    public static byte[] digest(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String hex(byte[] data) {
        return HexFormat.of().formatHex(digest(data));
    }

    public static String hex(String text) {
        return hex(text.getBytes(StandardCharsets.UTF_8));
    }

    /** 摘要的前 8 字节转 long，用作 PostgreSQL advisory lock 的键（D03 §4.6）。 */
    public static long leadingLong(String text) {
        return ByteBuffer.wrap(digest(text.getBytes(StandardCharsets.UTF_8)), 0, 8).getLong();
    }
}
