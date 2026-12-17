-- Process 模块处理状态表（P02 §2.4）。只有 process 模块写这些表。
create schema if not exists process;

create table process.file_status (
    file_id      uuid        primary key,
    resource_id  text        not null,
    variant      text        not null,
    status       text        not null check (status in ('succeeded', 'failed', 'skipped')),
    rows_read    integer     not null default 0,
    rows_written integer     not null default 0,
    error        text,
    duration_ms  integer     not null default 0,
    processed_at timestamptz not null default now()
);

create index file_status_resource_status_idx
    on process.file_status (resource_id, status, processed_at desc);
