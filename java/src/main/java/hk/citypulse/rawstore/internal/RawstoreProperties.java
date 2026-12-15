package hk.citypulse.rawstore.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 原始层配置（D03 §14）。 */
@ConfigurationProperties("citypulse.rawstore")
public record RawstoreProperties(String backend, LocalFs localFs, int bundleBatchSize) {

    public RawstoreProperties {
        bundleBatchSize = bundleBatchSize > 0 ? bundleBatchSize : 1000;   // D03 §6.1 每 1,000 个成员一批
        backend = backend == null || backend.isBlank() ? "local-fs" : backend;
        localFs = localFs == null ? new LocalFs(null) : localFs;
    }

    /** @param root BlobStore 根目录（ADR-004），相对路径相对于工作目录 */
    public record LocalFs(String root) {

        public LocalFs {
            root = root == null || root.isBlank() ? "../data" : root;
        }
    }
}
