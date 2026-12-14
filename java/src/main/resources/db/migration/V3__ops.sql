-- 采集层运行状态（D02 §2、P01 §2.4、§2.8）。只有 ingest 模块写这些表。
create schema if not exists ops;

-- 抓取任务（D02 §2.1）。幂等键唯一：多实例 / 多次 tick 对同一格子只会插入一次（P01 §2.8.1）。
create table ops.fetch_task (
    task_id          uuid primary key,
    resource_id      text        not null,
    source_id        text        not null,
    variant          text        not null default 'default',
    mode             text        not null check (mode in ('live', 'refetch', 'archive')),
    partition_key    text        not null default '',
    scheduled_at     timestamptz not null,
    deadline_at      timestamptz,
    idempotency_key  text        not null unique,
    status           text        not null check (status in ('pending', 'running', 'failed', 'succeeded', 'unchanged',
                                                            'conflict', 'skipped', 'superseded', 'quarantined',
                                                            'blocked', 'dead')),
    blocked_scope    text check (blocked_scope in ('SOURCE', 'RESOURCE')),
    attempts         integer     not null default 0,
    next_attempt_at  timestamptz not null,
    lease_until      timestamptz,
    lease_token      uuid,
    last_result      text,
    last_error       text,
    job_id           uuid,
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    constraint fetch_task_blocked_scope check ((status = 'blocked') = (blocked_scope is not null)),
    constraint fetch_task_lease check ((status = 'running') = (lease_token is not null and lease_until is not null))
);

create index fetch_task_due on ops.fetch_task (next_attempt_at) where status in ('pending', 'failed');
create index fetch_task_lease_idx on ops.fetch_task (lease_until) where status = 'running';
create index fetch_task_resource on ops.fetch_task (resource_id, status);
create index fetch_task_blocked on ops.fetch_task (source_id) where status = 'blocked';

-- 每次请求一条（D02 §2.3）。stale = 收尾时租约已丢失，只记日志、未改任务状态。
create table ops.fetch_log (
    log_id           bigint generated always as identity primary key,
    task_id          uuid        not null,
    resource_id      text        not null,
    source_id        text        not null,
    attempt          integer     not null,
    started_at       timestamptz not null,
    duration_ms      integer,
    http_status      integer,
    result           text        not null,
    landing_outcome  text,
    bytes            bigint,
    file_id          uuid,
    error            text,
    stale            boolean     not null default false,
    logged_at        timestamptz not null default now()
);

create index fetch_log_resource on ops.fetch_log (resource_id, started_at desc);
create index fetch_log_task on ops.fetch_log (task_id);

-- 条件请求与新鲜度（D02 §2.2）。更新规则见 P01 §2.8.3：CONFLICT、quarantined、失败一律不改。
create table ops.ingest_watermark (
    resource_id               text not null,
    variant                   text not null default 'default',
    partition_key             text not null default '',
    etag                      text,
    last_modified             text,
    last_change_hash          text,
    last_new_content_at       timestamptz,
    last_live_new_content_at  timestamptz,
    last_success_at           timestamptz,
    updated_at                timestamptz not null default now(),
    primary key (resource_id, variant, partition_key)
);

-- 源站健康（D02 §6.3、P01 §2.8.5）。V1 只有 healthy / down（P01 §4.2）。
create table ops.source_health (
    source_id             text primary key,
    state                 text        not null check (state in ('healthy', 'down')),
    since                 timestamptz not null,
    consecutive_failures  integer     not null default 0,
    reason                text,
    last_probe_at         timestamptz,
    updated_at            timestamptz not null default now()
);

-- 资源级暂停（D02 §6.5）：RESOURCE_GONE / ACCESS_DENIED 之后。config_key 变了自动解除，否则等手动 resume。
create table ops.resource_pause (
    resource_id  text primary key,
    reason       text        not null,
    config_key   text        not null,
    paused_at    timestamptz not null
);

-- 3c 的每晚补齐用（P01 §4.1：日常采集不用）。ShedLock 的标准表结构。
create table ops.shedlock (
    name        varchar(64)  primary key,
    lock_until  timestamptz  not null,
    locked_at   timestamptz  not null,
    locked_by   varchar(255) not null
);
