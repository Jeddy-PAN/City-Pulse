-- Mart 衍生分析层（D07、P05）。
-- DDL 统一由 Java 侧 Flyway 管理；写入方为 Python analytics-worker，读取方为 Java query 模块。
-- 遵循 D05 规则：不建跨 schema 物理外键（metric_id / entity_id 逻辑关联 core.dim_*）。

create schema if not exists mart;

create table mart.analysis_run (
    run_id        uuid        primary key,
    job_name      text        not null,
    algo_version  text        not null,
    window_from   timestamptz not null,
    window_to     timestamptz not null,
    status        text        not null check (status in ('running', 'succeeded', 'failed')),
    params        jsonb       not null default '{}'::jsonb,
    summary       jsonb       not null default '{}'::jsonb,
    started_at    timestamptz not null default now(),
    finished_at   timestamptz,
    error_message text
);

create index analysis_run_job_started_idx on mart.analysis_run (job_name, started_at desc);

create table mart.station_daily_summary (
    day_hkt      date             not null,
    metric_id    text             not null,
    entity_id    text             not null,
    sample_count integer          not null check (sample_count > 0),
    mean_val     double precision not null,
    min_val      double precision not null,
    max_val      double precision not null,
    p50_val      double precision not null,
    stddev_val   double precision,
    run_id       uuid             not null references mart.analysis_run(run_id),
    algo_version text             not null,
    updated_at   timestamptz      not null default now(),
    primary key (day_hkt, metric_id, entity_id)
);

create index station_daily_summary_metric_day_idx on mart.station_daily_summary (metric_id, day_hkt desc);

create table mart.urban_heat_island (
    ts                timestamptz      not null,
    grain             text             not null,
    urban_mean        double precision not null,
    rural_mean        double precision not null,
    uhi_delta         double precision not null,
    hottest_entity_id text             not null,
    hottest_val       double precision not null,
    coolest_entity_id text             not null,
    coolest_val       double precision not null,
    urban_count       integer          not null check (urban_count > 0),
    rural_count       integer          not null check (rural_count > 0),
    run_id            uuid             not null references mart.analysis_run(run_id),
    algo_version      text             not null,
    updated_at        timestamptz      not null default now(),
    primary key (ts, grain)
);

create index urban_heat_island_grain_ts_idx on mart.urban_heat_island (grain, ts desc);

create table mart.anomaly_event (
    event_id     uuid             primary key,
    metric_id    text             not null,
    entity_id    text             not null,
    ts           timestamptz      not null,
    detector     text             not null,
    observed_val double precision not null,
    baseline_val double precision not null,
    z_score      double precision not null,
    severity     text             not null check (severity in ('info', 'warning', 'critical')),
    details      jsonb            not null default '{}'::jsonb,
    run_id       uuid             not null references mart.analysis_run(run_id),
    algo_version text             not null,
    updated_at   timestamptz      not null default now(),
    unique (metric_id, entity_id, ts, detector)
);

create index anomaly_event_ts_severity_idx on mart.anomaly_event (ts desc, severity);
create index anomaly_event_metric_ts_idx on mart.anomaly_event (metric_id, ts desc);
