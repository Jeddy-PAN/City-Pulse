-- 存档包（D03 §5.3、§5.4、§6）。只有 rawstore 模块写。计数拆成列，便于每批原子累加。
create table raw.bundle (
    bundle_id           uuid primary key,                    -- UUIDv7
    resource_id         text        not null,
    variant             text        not null,
    partition_key       text        not null default '',
    sha256              text        not null,                -- 整包
    period              text        not null check (period in ('D', 'M')),
    bundle_timestamp    text        not null,                -- 如 20261209、20230701
    blob_id             uuid        not null references raw.blob,
    size                bigint      not null,
    fetched_at          timestamptz not null,
    request_url         text,
    status              text        not null check (status in ('landing', 'complete')),
    last_committed_seq  integer     not null default 0,      -- 断点：已提交的最后一个数据成员序号
    data_files          integer     not null default 0,
    new_versions        integer     not null default 0,
    extended            integer     not null default 0,
    split               integer     not null default 0,
    conflict            integer     not null default 0,
    seen                integer     not null default 0,
    invalid             integer     not null default 0,
    dictionary          integer     not null default 0,
    unknown             integer     not null default 0,
    time_from           timestamptz,                         -- 数据成员 archived_at 范围
    time_to             timestamptz,
    affected_from       timestamptz,                         -- 受影响区间（D03 §7）
    affected_to         timestamptz,
    config_revision     text,
    created_at          timestamptz not null default now(),
    completed_at        timestamptz,
    unique (resource_id, sha256)                             -- 同一个包重复下载只登记一次
);

create index bundle_timestamp_idx on raw.bundle (resource_id, period, bundle_timestamp);

-- 只登记有意义的成员：产生新版本的数据文件、无效文件、字典、无法识别的文件（D03 §5.4）。
-- 只算"看到" / 向前延伸 / 冲突的成员不逐条登记，计入 raw.bundle 的计数（冲突另有 raw.file(conflict = true)）。
create table raw.bundle_member (
    bundle_id    uuid        not null references raw.bundle,
    member_path  text        not null,
    kind         text        not null check (kind in ('data', 'invalid', 'dictionary', 'unknown')),
    archived_at  timestamptz,
    sha256       text,
    size         bigint,
    file_id      uuid references raw.file,
    reason       text,
    primary key (bundle_id, member_path)
);

alter table raw.file add constraint file_bundle_fk foreign key (bundle_id) references raw.bundle;
