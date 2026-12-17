# D08 服务层（Query API）设计

| 项目 | 内容 |
|---|---|
| 文档编号 | D08 |
| 版本 | v0.4（已随 P07-c 补充 `/api/v1/analytics/border-insights`） |
| 日期 | 2026-12-17 |
| 状态 | V1 只读目录、单指标时序、最新快照与 `mart.*` 衍生/跨领域分析接口均已落地；多指标对齐查询待扩展 |

---

## 1. 职责与模块边界

服务层（`hk.citypulse.query`）对外提供只读 HTTP JSON API，供前端可视化、数据探索与外部脚本消费。

- **允许依赖**：`shared`、`core :: api`（通过 `CoreQuery` 只读访问 `core.*`；通过模块内 `MartQueryRepository` 只读访问 Python 分析层写入的 `mart.*`，不直接碰 `core`/`rawstore`/`process` 模块内部表或类）。
- **版本前缀**：统一挂载在 `/api/v1`。
- **无状态只读**：不包含任何写操作；运维类补数/补跑接口归属于各自模块的 `/admin/*`（且仅在 `local` profile 开启）。

## 2. V1 接口规范

### 2.1 指标目录：`GET /api/v1/metrics`
返回已入库的全部指标定义（按 `datasetId` 归属各数据集，当前含 6 条天气指标与 8 条口岸客流指标）。

响应体：
```json
{
  "count": 14,
  "items": [
    {
      "metricId": "weather.temperature",
      "datasetId": "hko.regional_weather",
      "resourceId": "hko.regional_weather.temperature",
      "unit": "degC",
      "grain": "MIN_10",
      "description": "Air temperature"
    }
  ]
}
```

### 2.2 实体目录：`GET /api/v1/entities`
- 可选参数：`type`（按实体类型过滤，如 `weather_station`、`control_point`；为空时返回全部类型）。
- 响应体：`{ "count": N, "items": [EntityInfo...] }`。

### 2.3 单指标时序查询：`GET /api/v1/observations`

| 参数 | 必填 | 默认值 | 说明 |
|---|---|---|---|
| `metric` | 是 | — | 指标 ID（如 `weather.temperature`、`border.passengers.arrival.total`） |
| `entity` | 否 | 不限 | 实体 ID，支持逗号分隔或重复传参 |
| `from` | 否 | `to - 24h` | ISO-8601 时间起点（包含） |
| `to` | 否 | 当前 UTC 时刻 | ISO-8601 时间终点（不包含，半开区间 `[from, to)`） |
| `grain` | 否 | `MIN_10` | 时间粒度（大小写不敏感，对应 `Grain` 枚举，如 `MIN_10`、`HOUR`、`DAY`） |
| `limit` | 否 | `2000` | 返回条数上限，最大截断至 `10000` |

响应体：
```json
{
  "metricId": "weather.temperature",
  "grain": "MIN_10",
  "from": "2026-12-15T00:00:00Z",
  "to": "2026-12-17T00:00:00Z",
  "count": 256,
  "items": [
    {
      "ts": "2026-12-15T00:00:00Z",
      "entityId": "weather_station:HK Observatory",
      "value": 18.9,
      "attrs": {},
      "sourceFileId": "0193d2a0-..."
    }
  ]
}
```

### 2.4 最新快照查询：`GET /api/v1/latest`
一次返回指定指标下各实体的最新一条观测值及全局最新时间戳，供仪表盘 KPI 极值卡片与实时排行榜使用（底层基于 PostgreSQL `SELECT DISTINCT ON (entity_id) ... ORDER BY entity_id ASC, ts DESC`）。

| 参数 | 必填 | 默认值 | 说明 |
|---|---|---|---|
| `metric` | 是 | — | 指标 ID（空串返回 HTTP 400） |
| `grain` | 否 | `MIN_10` | 时间粒度（大小写不敏感，对应 `Grain` 枚举） |

响应体：
```json
{
  "metricId": "weather.temperature",
  "grain": "MIN_10",
  "latestTs": "2026-12-17T03:00:00Z",
  "count": 39,
  "items": [
    {
      "ts": "2026-12-17T03:00:00Z",
      "entityId": "weather_station:Chek Lap Kok",
      "value": 21.7,
      "attrs": {},
      "sourceFileId": "0193d2a0-..."
    }
  ]
}
```
无匹配数据时 `latestTs` 为 `null`、`count` 为 `0`、`items` 为空数组。

### 2.5 衍生分析只读查询：`/api/v1/analytics/*`
由 `AnalyticsController` + `MartQueryRepository` 直接只读 `mart.*` 表，时间窗口统一采用半开区间 `[from, to)`，参数绑定统一转 UTC `OffsetDateTime`。

| 接口 | 参数与默认值 | 说明 |
|---|---|---|
| `GET /api/v1/analytics/uhi` | `from`/`to`（同传或同省，默认 `[max(ts)+1s - 7d, max(ts)+1s)`）、`grain`（默认 `MIN_10`）、`limit`（默认 `2000`，最大 `10000`） | 按 `ts ASC` 返回香港城市热岛指数序列（含市区/郊区均温、`uhiDelta` 与极值站点） |
| `GET /api/v1/analytics/anomalies` | `from`/`to`（同上默认 7 天）、`metric`、`detector`（`spatial_mad` \| `temporal_jump`）、`severity`（`info` \| `warning` \| `critical`）、`excludeMountain`（默认 `false`）、`limit`（默认 `200`，最大 `2000`） | 按 `ts DESC, abs(z_score) DESC` 返回异常事件；`excludeMountain=true` 过滤 `details->>'station_tag' = 'mountain'` |
| `GET /api/v1/analytics/daily-summary` | `metric`（必填）、`day`（可选 `YYYY-MM-DD`，默认最新有数据 HKT 日）、`limit`（默认 `200`，最大 `1000`） | 返回该日各站均值/P50/极值/标准差/样本数及近 30 天内 `availableDays` |
| `GET /api/v1/analytics/border-insights` | `days`（默认 `90`，上限 `2500`，`<=0` 返回 `400`） | 返回最近 `days` 天按 `day_hkt ASC` 排序的 `mart.border_daily_flow`、`mart.border_summary_metric`（`weekday_vs_weekend_90d`、`huanggang_upgrade`、`weather_impact`）及最新 `border_flow` 运行元数据 `latestRun` |
| `GET /api/v1/analytics/runs` | `limit`（默认 `10`，最大 `50`） | 按 `started_at DESC` 返回最近分析作业运行审计记录（含 `algoVersion`、`status`、`summary`） |

## 3. 错误处理规范

参数缺失、类型转换失败（如非法 ISO-8601 时间或日期）、`from`/`to` 只传其一、`from >= to`、不支持的 `grain`/`detector`/`severity` 或 `limit`/`days <= 0`，统一返回 **HTTP 400** 与结构化 JSON：

```json
{ "error": "from 必须早于 to" }
```

## 4. 后续演进（V2）

1. **多指标对齐查询**：`GET /api/v1/aligned` 支持按时间桶（TimescaleDB `time_bucket`）对多个不同粒度的指标做重采样并对齐到同一时间轴。
2. **缓存与限流**：按 ADR-008，仅在出现明显热点读时引入只读缓存（Redis），不存唯一数据。
