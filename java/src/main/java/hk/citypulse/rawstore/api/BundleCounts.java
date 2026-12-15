package hk.citypulse.rawstore.api;

/** 存档包成员统计（D03 §5.3）。 */
public record BundleCounts(int dataFiles, int newVersions, int extended, int split, int conflict, int seen,
                           int invalid, int dictionary, int unknown) {

    public static final BundleCounts ZERO = new BundleCounts(0, 0, 0, 0, 0, 0, 0, 0, 0);

    public BundleCounts plus(BundleCounts o) {
        return new BundleCounts(dataFiles + o.dataFiles, newVersions + o.newVersions, extended + o.extended,
                split + o.split, conflict + o.conflict, seen + o.seen, invalid + o.invalid,
                dictionary + o.dictionary, unknown + o.unknown);
    }
}
