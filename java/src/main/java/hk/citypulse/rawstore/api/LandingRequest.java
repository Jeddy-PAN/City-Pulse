package hk.citypulse.rawstore.api;

import java.time.Instant;
import java.util.Map;

/**
 * live / refetch 交给原始层的内容（D02 §11.1）。
 *
 * @param datasetId      只用于存储路径（rawstore 不读 catalog，RV02 #2.2）
 * @param format         资源格式，决定压缩方式和扩展名
 * @param changeHash     采集层按 hash_scope 算好的值；为 null 时等于 sha256（D02 §3.2）
 * @param publishedAt    Last-Modified，没有为 null
 * @param configRevision 落地时的配置哈希，可为 null
 */
public record LandingRequest(
        VersionKey key,
        String datasetId,
        String format,
        RawMode mode,
        byte[] content,
        String changeHash,
        Instant fetchedAt,
        Instant publishedAt,
        String requestUrl,
        String finalUrl,
        Integer httpStatus,
        Map<String, String> headers,
        String sniffedType,
        String configRevision) {
}
