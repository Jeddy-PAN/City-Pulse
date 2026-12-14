package hk.citypulse.rawstore.api;

/** 一个版本的原始字节（已解压、已校验 sha256）。 */
public record RawContent(RawFileView file, byte[] bytes) {
}
