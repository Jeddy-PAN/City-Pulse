package hk.citypulse.ingest.internal;

import static hk.citypulse.ingest.internal.Db.odt;
import static hk.citypulse.ingest.internal.Db.ts;

import hk.citypulse.ingest.internal.Model.ClaimedTask;
import hk.citypulse.ingest.internal.Model.Completion;
import hk.citypulse.ingest.internal.Model.LogRow;
import hk.citypulse.ingest.internal.Model.NewTask;
import hk.citypulse.ingest.internal.Model.Watermark;
import hk.citypulse.rawstore.api.VersionKey;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** ops.* 表访问（V3__ops.sql）。只有 ingest 写这些表。调用方负责事务。 */
@Repository
class TaskRepository {

    private static final Logger log = LoggerFactory.getLogger(TaskRepository.class);

    private final JdbcClient jdbc;

    TaskRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 任务

    /** 插入任务；幂等键已存在时返回 false。 */
    boolean insertTask(NewTask t) {
        return jdbc.sql("""
                        insert into ops.fetch_task (task_id, resource_id, source_id, variant, mode, partition_key,
                                                    scheduled_at, deadline_at, idempotency_key, status, next_attempt_at)
                        values (:id, :r, :s, :v, :m, :p, :sched, :deadline, :key, 'pending', :next)
                        on conflict (idempotency_key) do nothing""")
                .param("id", t.taskId())
                .param("r", t.resourceId())
                .param("s", t.sourceId())
                .param("v", t.variant())
                .param("m", t.mode())
                .param("p", t.partitionKey())
                .param("sched", odt(t.scheduledAt()))
                .param("deadline", odt(t.deadlineAt()))
                .param("key", t.idempotencyKey())
                .param("next", odt(t.nextAttemptAt()))
                .update() == 1;
    }

    /** Tx1：领取到期任务并加租约（P01 §2.8.2）。{@code resourceId} 为 null 表示不限资源。 */
    List<ClaimedTask> claim(Instant now, int limit, String resourceId, Duration lease) {
        return jdbc.sql("""
                        with c as (
                            select task_id from ops.fetch_task
                            where status in ('pending', 'failed') and next_attempt_at <= :now
                              and (cast(:rid as text) is null or resource_id = cast(:rid as text))
                            order by next_attempt_at, task_id
                            limit :n
                            for update skip locked)
                        update ops.fetch_task t
                           set status = 'running', attempts = t.attempts + 1, lease_until = :lease,
                               lease_token = gen_random_uuid(), updated_at = now()
                          from c
                         where t.task_id = c.task_id
                        returning t.task_id, t.resource_id, t.source_id, t.variant, t.mode, t.partition_key,
                                  t.scheduled_at, t.deadline_at, t.idempotency_key, t.attempts, t.lease_token""")
                .param("now", odt(now))
                .param("rid", resourceId)
                .param("n", limit)
                .param("lease", odt(now.plus(lease)))
                .query(TaskRepository::claimed)
                .list();
    }

    /** Tx3：只有仍持有租约时才更新；被回收过（影响 0 行）返回 false。 */
    boolean complete(Completion c) {
        return jdbc.sql("""
                        update ops.fetch_task
                           set status = :s, blocked_scope = :bs, last_result = :r, last_error = :e,
                               next_attempt_at = coalesce(cast(:next as timestamptz), next_attempt_at),
                               lease_until = null, lease_token = null, updated_at = now()
                         where task_id = :id and status = 'running' and lease_token = :tok""")
                .param("s", c.status().db())
                .param("bs", c.blockedScope())
                .param("r", c.result())
                .param("e", truncate(c.error()))
                .param("next", odt(c.nextAttemptAt()))
                .param("id", c.taskId())
                .param("tok", c.leaseToken())
                .update() == 1;
    }

    void renewLease(UUID taskId, UUID token, Instant until) {
        jdbc.sql("""
                        update ops.fetch_task set lease_until = :u, updated_at = now()
                         where task_id = :id and lease_token = :tok and status = 'running'""")
                .param("u", odt(until)).param("id", taskId).param("tok", token)
                .update();
    }

    /** 租约过期的 running 任务回到 failed（进程崩溃、卡死），立即可以重新领取。 */
    int reap(Instant now) {
        return jdbc.sql("""
                        update ops.fetch_task
                           set status = 'failed', next_attempt_at = :now, lease_until = null, lease_token = null,
                               last_error = 'lease expired', updated_at = now()
                         where status = 'running' and lease_until < :now""")
                .param("now", odt(now))
                .update();
    }

    /** 收尾时刚熔断：把已标为 failed 的本任务改成 blocked(SOURCE)。 */
    void blockAfterBreak(UUID taskId) {
        jdbc.sql("""
                        update ops.fetch_task set status = 'blocked', blocked_scope = 'SOURCE', updated_at = now()
                         where task_id = :id and status = 'failed'""")
                .param("id", taskId)
                .update();
    }

    boolean hasOpenTask(String resourceId) {
        return jdbc.sql("""
                        select exists (select 1 from ops.fetch_task
                                        where resource_id = :r and status in ('pending', 'failed', 'running'))""")
                .param("r", resourceId).query(Boolean.class).single();
    }

    /** 源站恢复：未过截止的回到 pending，已过截止的 superseded（D02 §6.5）。 */
    int releaseSourceBlocked(String sourceId, Instant now) {
        return jdbc.sql("""
                        update ops.fetch_task
                           set status = case when deadline_at is not null and deadline_at <= :now
                                             then 'superseded' else 'pending' end,
                               blocked_scope = null, attempts = 0, next_attempt_at = :now, updated_at = now()
                         where status = 'blocked' and blocked_scope = 'SOURCE' and source_id = :s""")
                .param("now", odt(now)).param("s", sourceId)
                .update();
    }

    int supersedeResourceBlocked(String resourceId) {
        return jdbc.sql("""
                        update ops.fetch_task set status = 'superseded', blocked_scope = null, updated_at = now()
                         where status = 'blocked' and blocked_scope = 'RESOURCE' and resource_id = :r""")
                .param("r", resourceId)
                .update();
    }

    // ---------------------------------------------------------------- 抓取日志

    void insertLog(LogRow l) {
        jdbc.sql("""
                        insert into ops.fetch_log (task_id, resource_id, source_id, attempt, started_at, duration_ms,
                                                   http_status, result, landing_outcome, bytes, file_id, error, stale)
                        values (:t, :r, :s, :a, :start, :dur, :status, :result, :landing, :bytes, :file, :err, :stale)""")
                .param("t", l.taskId())
                .param("r", l.resourceId())
                .param("s", l.sourceId())
                .param("a", l.attempt())
                .param("start", odt(l.startedAt()))
                .param("dur", l.durationMs())
                .param("status", l.httpStatus())
                .param("result", l.result())
                .param("landing", l.landingOutcome())
                .param("bytes", l.bytes())
                .param("file", l.fileId())
                .param("err", truncate(l.error()))
                .param("stale", l.stale())
                .update();
    }

    // ---------------------------------------------------------------- 水位线（P01 §2.8.3）

    Optional<Watermark> watermark(VersionKey k) {
        return jdbc.sql("""
                        select * from ops.ingest_watermark
                         where resource_id = :r and variant = :v and partition_key = :p""")
                .param("r", k.resourceId()).param("v", k.variant()).param("p", k.partitionKey())
                .query((rs, i) -> new Watermark(rs.getString("etag"), rs.getString("last_modified"),
                        rs.getString("last_change_hash"), ts(rs, "last_new_content_at"),
                        ts(rs, "last_live_new_content_at"), ts(rs, "last_success_at")))
                .optional();
    }

    /** NEW_CONTENT（LIVE）：全部更新。没有 ETag 的新内容会清掉旧 ETag。 */
    void watermarkNewContent(VersionKey k, String etag, String lastModified, String changeHash, Instant at) {
        jdbc.sql("""
                        insert into ops.ingest_watermark as w (resource_id, variant, partition_key, etag, last_modified,
                               last_change_hash, last_new_content_at, last_live_new_content_at, last_success_at)
                        values (:r, :v, :p, :etag, :lm, :h, :at, :at, :at)
                        on conflict (resource_id, variant, partition_key) do update set
                            etag = excluded.etag, last_modified = excluded.last_modified,
                            last_change_hash = excluded.last_change_hash,
                            last_new_content_at = excluded.last_new_content_at,
                            last_live_new_content_at = excluded.last_live_new_content_at,
                            last_success_at = excluded.last_success_at, updated_at = now()""")
                .param("r", k.resourceId()).param("v", k.variant()).param("p", k.partitionKey())
                .param("etag", etag).param("lm", lastModified).param("h", changeHash).param("at", odt(at))
                .update();
    }

    /** UNCHANGED（200 看到 / 延伸，或 304）：ETag / Last-Modified 有新值才更新，并记成功时间。 */
    void watermarkUnchanged(VersionKey k, String etag, String lastModified, Instant at) {
        jdbc.sql("""
                        insert into ops.ingest_watermark as w (resource_id, variant, partition_key, etag, last_modified,
                               last_success_at)
                        values (:r, :v, :p, :etag, :lm, :at)
                        on conflict (resource_id, variant, partition_key) do update set
                            etag = coalesce(excluded.etag, w.etag),
                            last_modified = coalesce(excluded.last_modified, w.last_modified),
                            last_success_at = excluded.last_success_at, updated_at = now()""")
                .param("r", k.resourceId()).param("v", k.variant()).param("p", k.partitionKey())
                .param("etag", etag).param("lm", lastModified).param("at", odt(at))
                .update();
    }

    /** 存档补出了新版本：只更新"最后新内容时间"，不动 ETag 和 live 时间（P01 §2.8.3）。 */
    void watermarkArchiveNewContent(VersionKey k, Instant at) {
        jdbc.sql("""
                        insert into ops.ingest_watermark as w (resource_id, variant, partition_key, last_new_content_at)
                        values (:r, :v, :p, :at)
                        on conflict (resource_id, variant, partition_key) do update set
                            last_new_content_at = greatest(w.last_new_content_at, excluded.last_new_content_at),
                            updated_at = now()""")
                .param("r", k.resourceId()).param("v", k.variant()).param("p", k.partitionKey()).param("at", odt(at))
                .update();
    }

    // ---------------------------------------------------------------- 作业锁（ops.shedlock）

    /**
     * ShedLock 语义的锁：名字不存在或已过期时获得，锁到 {@code until}。多实例下同一作业只有一个实例执行。
     * 每晚补齐用"作业名 + 日期"作锁名、锁两天，所以一天只跑一次，重启后也不会重跑。
     */
    boolean tryLock(String name, Instant now, Instant until, String by) {
        return jdbc.sql("""
                        insert into ops.shedlock as l (name, lock_until, locked_at, locked_by)
                        values (:n, :until, :now, :by)
                        on conflict (name) do update set
                            lock_until = excluded.lock_until, locked_at = excluded.locked_at, locked_by = excluded.locked_by
                        where l.lock_until <= excluded.locked_at""")
                .param("n", name).param("until", odt(until)).param("now", odt(now)).param("by", by)
                .update() == 1;
    }

    // ---------------------------------------------------------------- 源站健康（P01 §2.8.5）

    void healthReset(String sourceId, Instant now) {
        jdbc.sql("""
                        insert into ops.source_health as h (source_id, state, since, consecutive_failures)
                        values (:s, 'healthy', :now, 0)
                        on conflict (source_id) do update set consecutive_failures = 0, updated_at = now()""")
                .param("s", sourceId).param("now", odt(now))
                .update();
    }

    /** 瞬时错误计数 +1；达到阈值时源站 down，返回 true。 */
    boolean healthFailure(String sourceId, int threshold, String reason, Instant now) {
        record Row(int failures, String state) {
        }
        Row row = jdbc.sql("""
                        insert into ops.source_health as h (source_id, state, since, consecutive_failures, reason)
                        values (:s, 'healthy', :now, 1, :reason)
                        on conflict (source_id) do update set
                            consecutive_failures = h.consecutive_failures + 1, reason = excluded.reason,
                            updated_at = now()
                        returning consecutive_failures, state""")
                .param("s", sourceId).param("now", odt(now)).param("reason", truncate(reason))
                .query((rs, i) -> new Row(rs.getInt(1), rs.getString(2)))
                .single();
        if (row.failures() >= threshold && "healthy".equals(row.state())) {
            healthDown(sourceId, "连续 " + row.failures() + " 次失败，最后一次：" + reason, now);
            return true;
        }
        return false;
    }

    void healthDown(String sourceId, String reason, Instant now) {
        jdbc.sql("""
                        insert into ops.source_health as h (source_id, state, since, consecutive_failures, reason)
                        values (:s, 'down', :now, 0, :reason)
                        on conflict (source_id) do update set
                            state = 'down',
                            since = case when h.state = 'down' then h.since else excluded.since end,
                            reason = excluded.reason, updated_at = now()""")
                .param("s", sourceId).param("now", odt(now)).param("reason", truncate(reason))
                .update();
        log.warn("Source {} is DOWN: {}", sourceId, reason);
    }

    void healthUp(String sourceId, Instant now) {
        jdbc.sql("""
                        insert into ops.source_health as h (source_id, state, since, consecutive_failures, last_probe_at)
                        values (:s, 'healthy', :now, 0, :now)
                        on conflict (source_id) do update set
                            state = 'healthy', since = excluded.since, consecutive_failures = 0, reason = null,
                            last_probe_at = excluded.last_probe_at, updated_at = now()""")
                .param("s", sourceId).param("now", odt(now))
                .update();
    }

    void touchProbe(String sourceId, Instant now) {
        jdbc.sql("update ops.source_health set last_probe_at = :now, updated_at = now() where source_id = :s")
                .param("s", sourceId).param("now", odt(now))
                .update();
    }

    Set<String> downSources() {
        return new HashSet<>(jdbc.sql("select source_id from ops.source_health where state = 'down'")
                .query(String.class).list());
    }

    List<String> downSourcesDueForProbe(Instant cutoff) {
        return jdbc.sql("""
                        select source_id from ops.source_health
                         where state = 'down' and (last_probe_at is null or last_probe_at < :cutoff)""")
                .param("cutoff", odt(cutoff))
                .query(String.class).list();
    }

    // ---------------------------------------------------------------- 资源级暂停

    void pause(String resourceId, String reason, String configKey, Instant now) {
        jdbc.sql("""
                        insert into ops.resource_pause (resource_id, reason, config_key, paused_at)
                        values (:r, :reason, :key, :now)
                        on conflict (resource_id) do update set
                            reason = excluded.reason, config_key = excluded.config_key, paused_at = excluded.paused_at""")
                .param("r", resourceId).param("reason", truncate(reason)).param("key", configKey).param("now", odt(now))
                .update();
        log.warn("Resource {} is PAUSED: {}", resourceId, reason);
    }

    /** 资源 ID → 暂停时的配置指纹。 */
    Map<String, String> pausedResources() {
        Map<String, String> out = new HashMap<>();
        jdbc.sql("select resource_id, config_key from ops.resource_pause")
                .query(rs -> {
                    out.put(rs.getString(1), rs.getString(2));
                });
        return out;
    }

    void unpause(String resourceId) {
        jdbc.sql("delete from ops.resource_pause where resource_id = :r").param("r", resourceId).update();
    }

    // ---------------------------------------------------------------- 工具

    private static ClaimedTask claimed(ResultSet rs, int rowNum) throws SQLException {
        return new ClaimedTask(
                rs.getObject("task_id", UUID.class),
                rs.getString("resource_id"),
                rs.getString("source_id"),
                rs.getString("variant"),
                rs.getString("mode"),
                rs.getString("partition_key"),
                ts(rs, "scheduled_at"),
                ts(rs, "deadline_at"),
                rs.getString("idempotency_key"),
                rs.getInt("attempts"),
                rs.getObject("lease_token", UUID.class));
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 2000 ? s : s.substring(0, 2000);
    }
}
