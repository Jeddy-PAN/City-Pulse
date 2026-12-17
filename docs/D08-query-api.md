# D08 服务层（Query API）设计

| 项目 | 内容 |
|---|---|
| 文档编号 | D08 |
| 版本 | v0.2（已随 Step 5a 补充 `/api/v1/latest`） |
| 日期 | 2026-12-17 |
| 状态 | V1 只读目录、单指标时序与最新快照接口已落地；多指标对齐查询与聚合待扩展 |

---

## 1. 职责与模块边界

服务层（`hk.citypulse.query`）对外提供只读 HTTP JSON API，供前端可视化、数据探索与外部脚本消费。

- **允许依赖**：`shared`、`core :: api`（通过 `CoreQuery` 只读访问，不直接碰数据库表或 `rawstore`/`process` 模块）。
- **版本前缀**：统一挂载在 `/api/v1`。
- **无状态只读**：不包含任何写操作；运维类补数/补跑接口归属于各自模块的 `/admin/*`（且仅在 `local` profile 开启）。

## 2. V1 接口规范

### 2.1 指标目录：`GET /api/v1/metrics`
返回已入库的全部指标定义。

响应体：
```json
{
  "count": 6,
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
- 可选参数：`type`（按实体类型过滤，如 `weather_station`；为空时返回全部类型）。
- 响应体：`{ "count": N, "items": [EntityInfo...] }`。

### 2.3 单指标时序查询：`GET /api/v1/observations`

| 参数 | 必填 | 默认值 | 说明 |
|---|---|---|---|
| `metric` | 是 | — | 指标 ID（如 `weather.temperature`） |
| `entity` | 否 | 不限 | 实体 ID，支持逗号分隔或重复传参 |
| `from` | 否 | `to - 24h` | ISO-8601 时间起点（包含） |
| `to` | 否 | 当前 UTC 时刻 | ISO-8601 时间终点（不包含，半开区间 `[from, to)`） |
| `grain` | 否 | `MIN_10` | 时间粒度（大小写不敏感，对应 `Grain` 枚举） |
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

## 3. 错误处理规范

参数缺失、类型转换失败（如非法 ISO-8601 时间）、`from >= to`、不支持的 `grain` 或 `limit <= 0`，统一返回 **HTTP 400** 与结构化 JSON：

```json
{ "error": "from 必须早于 to" }
```

## 4. 后续演进（V2）

1. **多指标对齐查询**：`GET /api/v1/aligned` 支持按时间桶（TimescaleDB `time_bucket`）对多个不同粒度的指标做重采样并对齐到同一时间轴。
2. **衍生分析查询**：接入 `mart` 后开放基线、异常事件与相关性查询接口。
3. **缓存与限流**：按 ADR-008，仅在出现明显热点读时引入只读缓存（Redis），不存唯一数据。
