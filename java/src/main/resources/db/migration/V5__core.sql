-- Core 统一数据模型（D00 §4.4、P02 §1.2）。只有 core 模块写这些表。
create schema if not exists core;

create table core.dim_metric (
    metric_id   text        primary key,
    dataset_id  text        not null,
    resource_id text        not null,
    unit        text        not null,
    grain       text        not null,
    description text,
    created_at  timestamptz not null default now()
);

create table core.dim_entity (
    entity_id   text        primary key,
    entity_type text        not null,
    name_en     text        not null,
    name_tc     text,
    district    text,
    attrs       jsonb       not null default '{}'::jsonb,
    created_at  timestamptz not null default now()
);

create index dim_entity_type_idx on core.dim_entity (entity_type, name_en);

create table core.observation (
    metric_id      text             not null references core.dim_metric(metric_id),
    entity_id      text             not null references core.dim_entity(entity_id),
    ts             timestamptz      not null,
    grain          text             not null,
    value          double precision not null,
    attrs          jsonb            not null default '{}'::jsonb,
    source_file_id uuid             not null,
    updated_at     timestamptz      not null default now(),
    primary key (metric_id, entity_id, ts, grain)
);

select create_hypertable('core.observation', 'ts',
    chunk_time_interval => interval '30 days',
    if_not_exists => true);

create index observation_metric_ts_idx on core.observation (metric_id, ts desc);
create index observation_source_file_idx on core.observation (source_file_id);
