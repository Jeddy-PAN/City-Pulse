package hk.citypulse.catalog.api;

/**
 * 资源的四个分类维度（D01 §3）。{@code revisions} 只在 {@code publication = CUMULATIVE} 时有值。
 */
public record Classification(
        Shape shape,
        Publication publication,
        Access access,
        Backfill backfill,
        Revisions revisions) {

    public enum Shape { SNAPSHOT, EVENT, STATISTIC, REFERENCE, RECORD }

    public enum Publication { OVERWRITE, ROLLING, CUMULATIVE, PARTITIONED }

    public enum Access { STATIC_FILE, PARAM_API }

    public enum Backfill { ARCHIVE, SELF_CONTAINED, API_WINDOW, NONE }

    public enum Revisions { NONE, POSSIBLE }
}
