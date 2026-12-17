-- Mart 口岸客流与跨领域（天气 × 客流）衍生分析层（P07-c）。
-- DDL 统一由 Java 侧 Flyway 管理；写入方为 Python analytics-worker，读取方为 Java query 模块。
-- 遵循 D05 规则：不建跨 schema 物理外键（entity_id 逻辑关联 core.dim_entity）。

create table mart.border_daily_flow (
    day_hkt                 date             primary key,
    day_type                text             not null check (day_type in ('weekday', 'weekend')),
    active_ports            integer          not null check (active_ports > 0),
    arrival_total           bigint           not null,
    departure_total         bigint           not null,
    net_flow                bigint           not null,
    total_traffic           bigint           not null,
    hk_residents_total      bigint           not null,
    mainland_visitors_total bigint           not null,
    other_visitors_total    bigint           not null,
    rolling_7d_total        double precision,
    top_port_entity_id      text             not null,
    top_port_total          bigint           not null,
    weather_mean_temp       double precision,
    weather_max_temp        double precision,
    weather_max_gust        double precision,
    weather_min_visibility  double precision,
    weather_flag            text             not null default 'unknown'
        check (weather_flag in ('normal', 'hot', 'windy', 'low_vis', 'adverse', 'unknown')),
    run_id                  uuid             not null references mart.analysis_run(run_id),
    algo_version            text             not null,
    updated_at              timestamptz      not null default now()
);

create index border_daily_flow_day_type_idx on mart.border_daily_flow (day_type, day_hkt desc);
create index border_daily_flow_weather_flag_idx on mart.border_daily_flow (weather_flag, day_hkt desc);

create table mart.border_summary_metric (
    summary_key   text        primary key,
    as_of_day_hkt date        not null,
    payload       jsonb       not null default '{}'::jsonb,
    run_id        uuid        not null references mart.analysis_run(run_id),
    algo_version  text        not null,
    updated_at    timestamptz not null default now()
);
