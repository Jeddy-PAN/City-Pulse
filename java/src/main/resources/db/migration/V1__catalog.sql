-- catalog 模块的表（D01 §9）。只有 catalog 模块写（D00 §5.4）。
-- 以 Git 中的 YAML 为准，这些表是启动时同步进来的运行时视图（ADR-005）。
-- 参考数据、覆盖范围、URL 历史、元数据同步记录等表随后续步骤加入。

create table catalog.config_revision (
    revision_id  bigint generated always as identity primary key,
    git_commit   text,                                   -- 来自环境变量 GIT_COMMIT，可为空
    content_hash text        not null,                   -- 整份配置的内容哈希
    loaded_at    timestamptz not null default now()
);

create table catalog.source (
    source_id    text primary key,
    tls_profile  text        not null,
    definition   jsonb       not null,                   -- sources.yaml 中该条的原始配置
    content_hash text        not null,
    retired      boolean     not null default false,     -- YAML 里删除后不物理删除
    revision_id  bigint      not null references catalog.config_revision,
    updated_at   timestamptz not null default now()
);

create table catalog.dataset (
    dataset_id   text primary key,
    ckan_id      text,
    provider     text        not null,
    title_en     text        not null,
    status       text        not null check (status in ('draft', 'active', 'superseded', 'retired')),
    definition   jsonb       not null,                   -- dataset.yaml 的 dataset 节（不含 resources）
    content_hash text        not null,
    revision_id  bigint      not null references catalog.config_revision,
    updated_at   timestamptz not null default now()
);

create table catalog.resource (
    resource_id  text primary key,
    dataset_id   text        not null references catalog.dataset,
    source_id    text        not null references catalog.source,
    shape        text        not null,
    publication  text        not null,
    access       text        not null,
    backfill     text        not null,
    definition   jsonb       not null,                   -- 该资源的原始配置
    content_hash text        not null,
    retired      boolean     not null default false,
    revision_id  bigint      not null references catalog.config_revision,
    updated_at   timestamptz not null default now()
);

create index resource_dataset_idx on catalog.resource (dataset_id);
