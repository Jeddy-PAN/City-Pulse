# P02 第 4 步实施计划：天气垂直切片（process + core + query）

| 项目 | 内容 |
|---|---|
| 文档编号 | P02 |
| 日期 | 2026-12-16 |
| 依据 | D00 v0.12、D01 v0.9、D03 v0.6、DS `hko.regional_weather` v0.3 |
| 范围 | 4a `core` 统一模型、4b `process` CSV 解码与映射、4c `query` 只读 API |
| 状态 | ✅ 已完成（4a `1d2cd6b`、4b `ae027ad`、4c `8f250a4`，99 个测试全绿；通用规则已反写 D04 / D05 / D08） |

> 本计划遵循“先跑通最小垂直切片，再沉淀通用设计文档”的原则：只以已落地的 `hko.regional_weather`（5 个资源）跑通 `rawstore → process → core → query` 全链路，不提前做 XLSX/JSON 解码器、航班明细宽表、Python 分析 worker 或复杂重采样。

---

## 0. 总览

| 子步骤 | 目标 | 依赖 Docker（测试） | 状态 |
|---|---|---|---|
| 4a | `core` 模块：`V5__core.sql`（TimescaleDB 超表 + 维度表）、`CoreWriter` / `CoreQuery` 接口与实现 | 集成测试需要 | ✅ 2026-12-16（`1d2cd6b`） |
| 4b | `process` 模块：CSV 解码器、映射配置、`V6__process.sql`、监听 `RawFileLanded` / `RawBundleLanded`、`/admin/process` 刷历史接口 | 集成测试需要 | ✅ 2026-12-17（`ae027ad`，1,259 真实文件 0 失败，落库 41,131 条） |
| 4c | `query` 模块：只读查询 API（指标、实体、时序查询）+ 真实天气数据端到端验收 | 集成测试需要 | ✅ 2026-12-17（`8f250a4`，99 测试全绿，`curl` 查通 6 指标 / 52 站 / 256 条天文台气温） |

每个子步骤结束时：本地终端运行 `./mvnw verify` 全部通过（含 `ModularityTests` 模块边界校验）→ 提交 → 进入下一步。

---

## 1. 4a `core` 统一数据模型

### 1.1 目标
建立 `core` schema 与模块化边界，提供幂等写入（给 `process`）和只读查询（给 `query`），不暴露内部表实现。

### 1.2 表结构（`V5__core.sql`）

- `core.dim_metric`
  - `metric_id text primary key`（如 `weather.temperature`、`weather.wind.speed`）
  - `dataset_id text not null`
  - `resource_id text not null`
  - `unit text not null`（如 `degC`、`%`、`km/h`、`hPa`、`km`）
  - `grain text not null`（对应 `shared.time.Grain`，如 `MIN_10`）
  - `description text`
  - `created_at timestamptz not null default now()`
- `core.dim_entity`
  - `entity_id text primary key`（格式 `<entity_type>:<canonical_name>`，如 `weather_station:HK Observatory`）
  - `entity_type text not null`（如 `weather_station`）
  - `name_en text not null`
  - `name_tc text`（暂可空，后续接 tc 变体或站点表时补）
  - `district text`（暂可空，后续空间对齐补）
  - `attrs jsonb not null default '{}'`
  - `created_at timestamptz not null default now()`
- `core.observation`（TimescaleDB 超表，按 `ts` 分区）
  - `metric_id text not null references core.dim_metric(metric_id)`
  - `entity_id text not null references core.dim_entity(entity_id)`
  - `ts timestamptz not null`（观测时间 `observed_at`，HKT 语义转 UTC 存储）
  - `grain text not null`
  - `value double precision not null`
  - `attrs jsonb not null default '{}'`（如风向 `{"wind_direction": "East"}`）
  - `source_file_id uuid not null`（逻辑溯源到 `raw.file.file_id`，不跨 schema 建物理外键）
  - `updated_at timestamptz not null default now()`
  - 主键：`(metric_id, entity_id, ts, grain)`
  - 超表创建：`SELECT create_hypertable('core.observation', 'ts', chunk_time_interval => interval '30 days', if_not_exists => true);`
  - 辅助索引：`(metric_id, ts desc)`、`(source_file_id)`

> 幂等写入：`INSERT INTO core.observation (...) VALUES (...) ON CONFLICT (metric_id, entity_id, ts, grain) DO UPDATE SET value = EXCLUDED.value, attrs = EXCLUDED.attrs, source_file_id = EXCLUDED.source_file_id, updated_at = now()`。

### 1.3 模块接口（`hk.citypulse.core.api`）
- `CoreWriter`：`ensureMetric(...)`、`ensureEntities(...)`、`upsertObservations(List<ObservationPoint>)`
- `CoreQuery`：`listMetrics()`、`listEntities(String entityType)`、`queryObservations(ObservationQuery)`
- 记录类型：`MetricInfo`、`EntityInfo`、`ObservationPoint`、`ObservationQuery`、`ObservationRecord`

---

## 2. 4b `process` 处理层（天气 CSV 解码与映射）

### 2.1 目标
消费 `rawstore` 落地的原始文件，按配置解码映射并幂等写入 `core.observation`；支持把本地已采集的 `2026-12-15` 存档包和 `2026-12-16` live 文件刷入 `core`。

### 2.2 真实样本表头与映射规则（已从本地 `data/bundles` 核实）

| resource_id | 真实 CSV 表头 | 产出指标（`metric_id` / `unit`） | 特殊处理 |
|---|---|---|---|
| `temperature` | `Date time,Automatic Weather Station,Air Temperature(degree Celsius)` | `weather.temperature` / `degC` | `N/A` 与空值跳过 |
| `humidity` | `Date time,Automatic Weather Station,Relative Humidity(percent)` | `weather.humidity` / `%` | `N/A` 与空值跳过 |
| `pressure` | `Date time,Automatic Weather Station,Mean Sea Level Pressure(hPa)` | `weather.pressure` / `hPa` | `N/A` 与空值跳过 |
| `wind` | `Date time,Automatic Weather Station,10-Minute Mean Wind Direction(Compass points),10-Minute Mean Speed(km/hour),10-Minute Maximum Gust(km/hour)` | `weather.wind.speed` / `km/h`<br>`weather.wind.gust` / `km/h` | 同一行拆出 2 条观测；风向写入 `attrs.wind_direction`（含 `Calm` / `Variable`） |
| `visibility` | `Date time,Automatic Weather Station,10 minute mean visibility`（带 BOM） | `weather.visibility` / `km` | 去 UTF-8 BOM、去引号和后缀 ` km` 后转数值 |

通用约定：
- 时间列 `Date time` 格式固定为 `yyyyMMddHHmm`，按 `Asia/Hong_Kong`（`Hkt.ZONE`）解析为 `Instant`；
- `grain` 统一为 `Grain.MIN_10`；
- 缺测值（`N/A`、空串、`-`）跳过该指标行，**绝不当 0 处理**。

### 2.3 配置与 Schema（最小增量）
- 在 `datasets/hko.regional_weather/mappings/` 放置各资源的映射 YAML，并在 `dataset.yaml` 的资源项上挂接 `mapping: mappings/<name>.yaml`（同时在 `contracts/catalog/dataset.schema.json` 放行 `mapping` 字段，由 `catalog` 模块透传映射路径或内容，或在 `process` 侧按 `catalog.root` 读取——以不破坏 `ModularityTests` 为准）。
- 轻量 CSV 解析器：手写 RFC 4180 解析器（支持 UTF-8 BOM、引号包裹、行尾空列容忍），本步不引入额外第三方库。

### 2.4 处理状态表（`V6__process.sql`）
新建 `process` schema 与 `process.file_status` 表，记录每个 `file_id` 的处理状态（`succeeded` / `failed` / `skipped`）、读写行数、错误信息与耗时，便于幂等检查、排查隔离与手动重跑。

### 2.5 触发机制
- **自动监听**：`@ApplicationModuleListener` 监听 `RawFileLanded` 与 `RawBundleLanded`（后者调用 `RawStore.forEachNewMember` 批量处理）；仅处理主变体（`primary: true`，跳过 `tc` / `labels_only` 变体，避免被误判为解析失败）。
- **手动触发（仅 `local` profile）**：`/admin/process/resource/{resourceId}`（通过 `RawStore.versions(...)` 扫描主变体已有版本补跑）和 `/admin/process/file/{fileId}`，方便验证已落地的历史存档。

---

## 3. 4c `query` 查询层

### 3.1 目标
提供最简只读 REST API，验证从原始数据到对外查询的完整闭环。

### 3.2 接口清单（`hk.citypulse.query`）
- `GET /api/v1/metrics`：返回已入库指标列表（`metricId`、`unit`、`grain`、`datasetId`）
- `GET /api/v1/entities?type=weather_station`：返回观测实体列表
- `GET /api/v1/observations`：
  - 参数：`metric`（必填）、`entity`（可选，支持逗号分隔多个站点）、`from`（ISO-8601，可选，默认最近 24 小时）、`to`（ISO-8601，可选，默认当前时刻）、`grain`（可选，默认 `MIN_10`）、`limit`（默认 2000，上限 10000）
  - 返回：按 `ts` 升序排列的观测序列（含 `ts`、`entityId`、`value`、`attrs`、`sourceFileId`）。

---

## 4. 测试与验收

1. **自动化测试（`./mvnw verify` 全绿）**
   - `ModularityTests`：新增 `core`、`process`、`query` 三个模块后，模块边界依然合法（`process` 只调 `rawstore.api`、`catalog.api`、`core.api`；`query` 只调 `core.api`）。
   - 单测：CSV 解析器（BOM、引号、空行、尾逗号）、天气映射规则（缺测 `N/A`、风向属性、能见度 `"30 km"` 去单位、HKT 时间解析）。
   - Testcontainers 集成测试：`core` 幂等 upsert 与查询、`process` 端到端消费 `RawFileLanded` 落库、`query` MockMvc/WebTestClient 查询验证。
2. **本机真实数据验收**
   - 本地 `spring-boot:run -Dspring-boot.run.profiles=local` 启动；
   - 触发一次 `/admin/process/resource/hko.regional_weather.temperature`（以及其余 4 个资源），确认 `core.observation` 写入成功；
   - 用 `curl` 查询 `GET /api/v1/observations?metric=weather.temperature&entity=weather_station:HK%20Observatory`，返回 2026-12-15～12-16 真实的 10 分钟气温时间序列。

---

## 5. 本步不做（切片跑通后再决定）

- XLSX / JSON / XML 解码器与通用表达式引擎
- 气象站坐标与香港 18 区空间对齐（`dim_entity.district` 暂留空）
- `RawTimelineAdjusted` 触发的局部重算（天气快照以文件内 `Date time` 为主，不依赖 `first_seen_at`）
- 多指标对齐查询与重采样（D08 下一版加）
- Python `analytics-worker` 与 Outbox 事件 `ObservationsUpserted`
