# D05 统一数据模型与存储设计

| 项目 | 内容 |
|---|---|
| 文档编号 | D05 |
| 版本 | v0.1（初稿，已由 P02 天气垂直切片验证） |
| 日期 | 2026-12-17 |
| 状态 | `core` 维度表与 TimescaleDB 超表已落地验证；`staging` / `mart` 待后续接入 |

> 遵循 D00 §0.1 与 ADR-004 / ADR-010：单实例 PostgreSQL 17（TimescaleDB + PostGIS），按 schema 做逻辑隔离，统一使用 Spring `JdbcClient` / `JdbcTemplate` + Flyway（不用 JPA）。

---

## 1. Schema 分区与权限边界

| Schema | 负责模块 | 迁移脚本 | 当前状态 |
|---|---|---|---|
| `catalog` | `catalog` | `V1__catalog.sql` | ✅ 已落地 |
| `raw` | `rawstore` | `V2__raw.sql`、`V4__bundle.sql` | ✅ 已落地 |
| `ops` | `ingest` | `V3__ops.sql` | ✅ 已落地 |
| `core` | `core` | `V5__core.sql` | ✅ 已落地 |
| `process` | `process` | `V6__process.sql` | ✅ 已落地 |
| `staging` | `process` | 待定 | 明细型数据集（如航班）接入时建立 |
| `mart` | Python `analytics-worker` | 待定 | 衍生分析层（D07）接入时建立 |

规则：模块禁止跨 schema 直接读写表，也不建跨 schema 物理外键（如 `core.observation.source_file_id` 逻辑指向 `raw.file.file_id`）。

## 2. Core 层表结构（`V5__core.sql`）

### 2.1 `core.dim_metric`（指标维度）
- 主键：`metric_id`（分层命名，如 `weather.temperature`、`weather.wind.speed`）。
- 字段：`dataset_id`、`resource_id`、`unit`、`grain`（对应 `Grain` 枚举）、`description`、`created_at`。
- 写入采用 `ON CONFLICT (metric_id) DO UPDATE`，保留已有非空描述。

### 2.2 `core.dim_entity`（观测实体维度）
- 主键：`entity_id`（规范格式 `<entity_type>:<canonical_name>`）。
- 字段：`entity_type`、`name_en`、`name_tc`（可空）、`district`（香港 18 区，后续空间对齐补）、`attrs jsonb`、`created_at`。
- 索引：`(entity_type, name_en)`。
- **并发防死锁约定**：批量 upsert 实体时在应用层用 `TreeMap` 按 `entity_id` 排序去重，确保多个事件监听器并发写入时以一致顺序加行锁，避免 PostgreSQL 死锁。

### 2.3 `core.observation`（统一数值时序超表）
- **TimescaleDB 超表**：按 `ts` 分区，`chunk_time_interval => interval '30 days'`。
- **联合主键**：`(metric_id, entity_id, ts, grain)`（包含分区列 `ts`，满足 TimescaleDB 超表约束）。
- 字段：
  - `metric_id` / `entity_id`：外键关联 `core.dim_metric` / `core.dim_entity`；
  - `ts timestamptz`：业务观测时间（`observed_at`），UTC 存储；
  - `grain text`：时间粒度；
  - `value double precision not null`：必须为有限数值（`Double.isFinite`）；
  - `attrs jsonb not null default '{}'`：轻量非数值维度（如风向）；
  - `source_file_id uuid not null`：原始文件血缘指针；
  - `updated_at timestamptz not null default now()`。
- 索引：`(metric_id, ts desc)`、`(source_file_id)`。
- **幂等写入**：使用 `JdbcTemplate.batchUpdate` 批量执行 `ON CONFLICT (metric_id, entity_id, ts, grain) DO UPDATE`，覆盖更新 `value`、`attrs`、`source_file_id` 与 `updated_at`。

## 3. 访问约定与编码规范

- **模块接口（`hk.citypulse.core.api`）**：对外仅暴露 `CoreWriter`（给 `process`）与 `CoreQuery`（给 `query`）。
- **时间类型绑定**：PostgreSQL JDBC 不直接绑定 `Instant`，统一用 `OffsetDateTime.ofInstant(t, ZoneOffset.UTC)` 写入、读取后 `.toInstant()`。
- **查询窗口语义**：统一采用半开区间 `[from, to)`（`ts >= :from and ts < :to`），按 `ts asc, entity_id asc` 排序并强制 `limit` 上限（默认 2,000，最大 10,000）。

## 4. 后续演进边界

1. **明细型数据（Staging vs Core）**：像航班这类单条业务记录不强塞入 `core.observation`，应存入 `staging` 领域宽表，再按时间粒度聚合出数值指标（如每小时架次、延误率）进入 `core.observation`。
2. **TimescaleDB 压缩**：未来对历史 chunk 开启列式压缩时，需提前评估超表上外键（`references core.dim_*`）在对应 TimescaleDB 版本下的兼容性限制。
3. **空间与日历维度**：引入地理对齐与节假日基线时，补充 `core.dim_calendar`、`core.dim_event` 及 `dim_entity` 的 PostGIS 几何列。
