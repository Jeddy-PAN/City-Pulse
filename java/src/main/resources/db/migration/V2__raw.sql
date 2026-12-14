-- rawstore 模块的表（D03 §5）。只有 rawstore 模块写（D00 §5.4）。
-- 表结构以本脚本为准；存档包相关的 raw.bundle / raw.bundle_member 在 3c（V4）加入。

create table raw.blob (
    blob_id       uuid primary key,
    resource_id   text        not null,
    sha256        text        not null,                 -- 编码前字节的 SHA-256
    storage_key   text        not null,                 -- BlobStore 中的 key（D03 §8.2）
    size_original bigint      not null,
    size_stored   bigint      not null,
    codec         text        not null check (codec in ('zstd', 'none')),
    media_type    text,
    stored_at     timestamptz not null default now(),
    unique (resource_id, sha256)                        -- 同一资源相同内容只存一份（D03 §4.8）
);

create table raw.file (
    file_id         uuid primary key,                   -- UUIDv7
    resource_id     text        not null,
    variant         text        not null,               -- 无语言变体时为 'default'
    partition_key   text        not null default '',    -- 不分区时为 ''
    version_time    timestamptz not null,               -- 创建时的内容时间，之后不变
    sha256          text        not null,
    change_hash     text        not null,
    location_kind   text        not null check (location_kind in ('blob', 'bundle_member')),
    blob_id         uuid references raw.blob,
    bundle_id       uuid,                               -- 3c 加外键
    member_path     text,
    mode            text        not null check (mode in ('live', 'refetch', 'archive')),
    fetched_at      timestamptz,
    archived_at     timestamptz,
    published_at    timestamptz,                        -- Last-Modified
    request_url     text,
    final_url       text,
    http_status     integer,
    headers         jsonb,
    bom             boolean     not null default false,
    sniffed_type    text,
    first_seen_at   timestamptz not null,               -- 已确认区间（D03 §4.1）
    last_seen_at    timestamptz not null,
    start_uncertain boolean     not null default false, -- 拆分时找不到确切起点（D03 §4.5）
    derived_from    uuid references raw.file,           -- 拆分产生的 p′ 指向原版本
    conflict        boolean     not null default false, -- 同刻冲突，不进时间线（D03 §4.2 规则 0）
    redundant       boolean     not null default false, -- 只由维护任务设置
    config_revision text,
    created_at      timestamptz not null default now(),
    check (first_seen_at <= last_seen_at),
    check ((location_kind = 'blob' and blob_id is not null)
        or (location_kind = 'bundle_member' and bundle_id is not null and member_path is not null))
);

-- 时间线上同一时刻只能有一个版本（D03 §4.1，RV02 #1.1）
create unique index file_timeline_uq on raw.file (resource_id, variant, partition_key, first_seen_at)
    where not redundant and not conflict;

create index file_key_idx on raw.file (resource_id, variant, partition_key, first_seen_at);

-- 确认记录：按版本键 + 时间，不含 file_id，拆分后仍然有效（D03 §5.7，RV02 #1.2）
create table raw.sighting (
    resource_id   text        not null,
    variant       text        not null,
    partition_key text        not null default '',
    seen_at       timestamptz not null,
    change_hash   text        not null,
    mode          text        not null check (mode in ('live', 'refetch')),
    primary key (resource_id, variant, partition_key, seen_at)
);

create table raw.quarantine (
    quarantine_id uuid primary key,
    resource_id   text        not null,
    reason        text        not null,
    sniffed_type  text,
    storage_key   text        not null,
    sha256        text        not null,
    size          bigint      not null,
    request_url   text,
    http_status   integer,
    fetched_at    timestamptz not null,
    created_at    timestamptz not null default now()
);

create index quarantine_resource_idx on raw.quarantine (resource_id, fetched_at);
