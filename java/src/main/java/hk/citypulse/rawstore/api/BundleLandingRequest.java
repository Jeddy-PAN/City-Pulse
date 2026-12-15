package hk.citypulse.rawstore.api;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;

/**
 * 存档包落地请求（D03 §6.1、§9）。整包已由调用方下载到本地文件，原始层复制保存，调用方随后可以删除该文件。
 *
 * @param key               版本键（包里的数据成员都属于这个键）
 * @param period            {@code D} 日包 / {@code M} 月包
 * @param bundleTimestamp   包的时间戳，如 {@code 20261209}、{@code 20230701}
 * @param file              下载好的 zip
 * @param expectedFilenames 数据成员的原文件名（当前 URL 和 url_history 的文件名，D03 §6.2）
 */
public record BundleLandingRequest(
        VersionKey key,
        String datasetId,
        String period,
        String bundleTimestamp,
        Path file,
        Instant fetchedAt,
        String requestUrl,
        Set<String> expectedFilenames,
        String configRevision) {

    public BundleLandingRequest {
        expectedFilenames = Set.copyOf(expectedFilenames);
    }
}
