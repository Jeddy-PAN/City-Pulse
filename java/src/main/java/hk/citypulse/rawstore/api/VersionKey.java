package hk.citypulse.rawstore.api;

import java.util.Objects;

/**
 * 版本键（D03 §2）。没有语言变体时 {@code variant = "default"}；不分区时 {@code partitionKey = ""}。
 */
public record VersionKey(String resourceId, String variant, String partitionKey) {

    public VersionKey {
        Objects.requireNonNull(resourceId, "resourceId");
        variant = variant == null || variant.isBlank() ? "default" : variant;
        partitionKey = partitionKey == null ? "" : partitionKey;
    }

    public static VersionKey of(String resourceId) {
        return new VersionKey(resourceId, null, null);
    }
}
