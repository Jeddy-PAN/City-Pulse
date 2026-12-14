package hk.citypulse.catalog.internal;

/** 一次同步的结果。 */
public record SyncResult(long revisionId, Counts sources, Counts datasets, Counts resources) {

    public record Counts(int inserted, int updated, int unchanged, int retired) {

        public boolean changed() {
            return inserted + updated + retired > 0;
        }
    }

    public boolean changed() {
        return sources.changed() || datasets.changed() || resources.changed();
    }
}
