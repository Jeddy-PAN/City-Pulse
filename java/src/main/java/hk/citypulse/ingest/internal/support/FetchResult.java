package hk.citypulse.ingest.internal.support;

/** 一次请求的结果类型（D02 §6.1）。 */
public enum FetchResult {
    NEW_CONTENT,
    UNCHANGED,
    CONFLICT,
    TRANSIENT_ERROR,
    REQUEST_REJECTED,
    RESOURCE_GONE,
    CONTENT_MISMATCH,
    ACCESS_DENIED,
    CONFIG_ERROR
}
