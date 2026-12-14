package hk.citypulse.catalog.api;

/**
 * 语言变体（D01 §2.3）。{@code url} 为空表示与资源的 URL 相同。
 * 非主变体只用于取中文标签。
 */
public record Variant(String lang, String url, boolean primary, boolean labelsOnly) {
}
