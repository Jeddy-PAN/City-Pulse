package hk.citypulse.rawstore.api;

/**
 * 存档包成员的内容判断（D03 §6.1、§9）。由调用方（ingest）按资源配置实现，原始层只调用，不解析内容。
 */
@FunctionalInterface
public interface ContentInspector {

    Inspection inspect(byte[] content);

    /**
     * @param changeHash 判断新版本用的哈希（无效时可为 null）
     * @param valid      false 时不进时间线（例如只有表头的空 CSV）
     * @param reason     无效原因
     */
    record Inspection(String changeHash, boolean valid, String reason) {

        public static Inspection valid(String changeHash) {
            return new Inspection(changeHash, true, null);
        }

        public static Inspection invalid(String reason) {
            return new Inspection(null, false, reason);
        }
    }
}
