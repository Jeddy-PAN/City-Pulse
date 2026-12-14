package hk.citypulse.rawstore.api;

/** 落地结果（D03 §4.2 的 5 条规则）。 */
public enum LandingOutcome {
    /** 规则 4：新版本。 */
    NEW_VERSION,
    /** 规则 1：与前一版本相同，只更新 last_seen_at。 */
    SEEN,
    /** 规则 3：与后一版本相同，把它的起点前移。 */
    EXTENDED,
    /** 规则 2：插在前一版本的已确认区间中间，拆分。 */
    SPLIT,
    /** 规则 0：同一时刻已有不同内容，不进时间线。 */
    CONFLICT;

    /** 对应 D02 §6.1 的 NEW_CONTENT。 */
    public boolean newContent() {
        return this == NEW_VERSION || this == SPLIT;
    }
}
