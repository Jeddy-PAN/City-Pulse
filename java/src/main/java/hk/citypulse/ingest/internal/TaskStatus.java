package hk.citypulse.ingest.internal;

import java.util.Locale;

/** 任务状态（D02 §2.1、§6.4）。BLOCKED 是挂起态，其余非 PENDING / RUNNING / FAILED 的都是终态。 */
enum TaskStatus {
    PENDING, RUNNING, FAILED, SUCCEEDED, UNCHANGED, CONFLICT, SKIPPED, SUPERSEDED, QUARANTINED, BLOCKED, DEAD;

    String db() {
        return name().toLowerCase(Locale.ROOT);
    }
}
