# P05 第 6 步实施计划：Python 衍生分析层（D07）与前端洞察视图

| 项目 | 内容 |
|---|---|
| 文档编号 | P05 |
| 日期 | 2026-12-17 |
| 依据 | D00 v0.13、D05 v0.1、D07 v0.1、D08 v0.2 |
| 范围 | P05-a：Flyway `V7__mart.sql` + `python/` 分析 worker（已完成，`24029b0`）；P05-b：Java 只读分析 API + 前端「城市洞察」视角 |
| 状态 | P05-a 已提交（`24029b0`）；P05-b 已实现、实库联调与静态 Review 通过，待提交 |

---

## 0. 阶段拆分

| 子步骤 | 负责端 | 目标 | 状态 |
|---|---|---|---|
| **P05-a** | Gemini App（DDL + 文档）→ Antigravity（`python/` 实现、测试与实库冒烟）→ Gemini App Review | `V7__mart.sql` + `python/`（`uv` + `psycopg 3` + 3 个分析器 + `pytest`） | ✅ 已提交（`24029b0`） |
| **P05-b** | Gemini App（接口契约与规划）→ Antigravity（Java `query` + `web/` 实现与联调）→ Gemini App Review | `/api/v1/analytics/{uhi,anomalies,daily-summary,runs}` + `web/`「城市洞察」Tab | ✅ Review 通过，待提交 |

---

## 1. P05-a 实施细则（✅ 已完成，见 `24029b0`）

- `V7__mart.sql` 已通过 `cd java && ./mvnw verify`（100/100）并同步应用至本机 PG；
- `python/`（`uv` + `psycopg 3` + `numpy` + `pytest`）10 单测全绿，实库 67,640 条观测连续两次 `run --window 7d` 幂等通过（`station_daily_summary` 614 行、`urban_heat_island` 960 行、`anomaly_event` 2,055 行）。

---

## 2. P05-b 实施细则（本轮范围：Java 只读 API + 前端「城市洞察」视图）

### 2.1 后端只读接口（`hk.citypulse.query.internal`）
遵循 `D00 §5.4` 与 Spring Modulith 约束：`mart` 由 Python `analytics-worker` 写入、Java `query` 模块只读，因此在 `hk.citypulse.query.internal` 新增 `MartQueryRepository`（使用 `JdbcClient` + Jackson 3 `tools.jackson.databind.ObjectMapper` 解析 `jsonb`）与 `AnalyticsController`（挂载 `/api/v1/analytics`），无需改动 `query/package-info.java` 的模块依赖。

所有 `timestamptz` 绑定统一转 UTC `OffsetDateTime`，读取转 `Instant`；时间窗口采用半开区间 `[from, to)`；非法参数统一返回 HTTP 400 `{ "error": "..." }`。

1. **`GET /api/v1/analytics/uhi`**
   - 参数：`from`（可选 ISO-8601）、`to`（可选 ISO-8601）、`grain`（默认 `MIN_10`）、`limit`（默认 `2000`，最大 `10000`）。
   - 若 `from`/`to` 均未传：以 `mart.urban_heat_island` 中对应 `grain` 的 `max(ts) + 1s` 为 `to`（空表则用 `clock.instant()`），`from = to - 7d`；只传其一返回 400，`from >= to` 返回 400。
   - 响应：`{ grain, from, to, count, items: [{ ts, grain, urbanMean, ruralMean, uhiDelta, hottestEntityId, hottestVal, coolestEntityId, coolestVal, urbanCount, ruralCount, runId, algoVersion }] }`，按 `ts ASC` 排序。

2. **`GET /api/v1/analytics/anomalies`**
   - 参数：`from`（可选）、`to`（可选）、`metric`（可选）、`detector`（可选：`spatial_mad` | `temporal_jump`）、`severity`（可选：`info` | `warning` | `critical`）、`excludeMountain`（可选 boolean，默认 `false`；为 `true` 时过滤 `coalesce(details->>'station_tag', '') <> 'mountain'`）、`limit`（默认 `200`，最大 `2000`）。
   - 若 `from`/`to` 均未传：以 `mart.anomaly_event` 中 `max(ts) + 1s` 为 `to`（空表则 `clock.instant()`），`from = to - 7d`。
   - 响应：`{ from, to, count, items: [{ eventId, metricId, entityId, ts, detector, observedVal, baselineVal, zScore, severity, details, runId, algoVersion }] }`，按 `ts DESC, abs(z_score) DESC` 排序。

3. **`GET /api/v1/analytics/daily-summary`**
   - 参数：`metric`（必填，空串返回 400）、`day`（可选 `YYYY-MM-DD`，未传时自动取该指标在 `mart.station_daily_summary` 中的最新 `day_hkt`）、`limit`（默认 `200`，最大 `1000`）。
   - 响应：`{ metricId, dayHkt, availableDays: [...], count, items: [{ dayHkt, metricId, entityId, sampleCount, meanVal, minVal, maxVal, p50Val, stddevVal, runId, algoVersion }] }`，`availableDays` 按降序返回最近 30 天内有数据的日期，`items` 按 `mean_val DESC, entity_id ASC` 排序。

4. **`GET /api/v1/analytics/runs`**
   - 参数：`limit`（默认 `10`，最大 `50`）。
   - 响应：`{ count, items: [{ runId, jobName, algoVersion, windowFrom, windowTo, status, summary, startedAt, finishedAt, errorMessage }] }`，按 `started_at DESC` 排序。

5. **后端测试**：
   - `AnalyticsControllerTests`（校验参数校验 400、默认值、`excludeMountain` 透传与响应结构）；
   - `AnalyticsIntegrationTests`（Testcontainers PG17 写入样例 `mart.*` 数据，验证 4 个接口端到端返回与 `excludeMountain=true` 过滤效果）；
   - `cd java && ./mvnw verify` 全部通过（含 `ModularityTests`）。

### 2.2 前端「城市洞察」视图（`web/src/components/InsightsView.tsx`）
- **导航与 URL 状态**：
  - 顶部视图 Tab 扩展为 4 项：`全港对比 (overview)` / `全港地图 (map)` / `单站脉搏 (station)` / `城市洞察 (insights)`；
  - `urlState.ts` 的 `ViewMode` 扩展为 `'overview' | 'map' | 'station' | 'insights'`，`insights` 模式同步 `view=insights&window=<range>`。
- **页面 4 个核心区块（延续暖纸色编辑风与既有 `echarts/core` 按需组件，不新增重型 ECharts 图表模块）**：
  1. **4 张洞察 KPI 卡片**：
     - 窗口平均热岛温差（`uhiDelta` 均值 + 单位 `°C`）；
     - 峰值热岛温差（最大 `uhiDelta` + 发生时间 HKT）；
     - 异常事件数（展示当前筛选结果数 + 其中 `temporal_jump` 短时突变数）；
     - 最近分析运行（最新 `succeeded` 的 `algoVersion` + 完成时间 HKT + 读取观测数）。
  2. **香港城市热岛指数（UHI）联动折线图**：
     - 使用已注册的 `LineChart` 展示 `uhiDelta`（热岛温差，带 `0 °C` 参考感/暖红主线）及 `urbanMean` / `ruralMean`（市区/郊区均温，可图例开关），带底部 `dataZoom` 与 HTML 转义 Tooltip（含 HKT 时间、市区/郊区均温、温差、该时刻全港最高/最低站及站点数）；
     - 容器常驻 + 兄弟覆盖层处理加载态与空态（空态提示运行 `cd python && uv run citypulse-analytics run --window 7d`），`ResizeObserver` + `dispose()` 清理完整。
  3. **异常事件时间线面板**：
     - 提供筛选器：检测器（全部 / `temporal_jump` 短时突变 / `spatial_mad` 空间离群）、级别（全部 / `critical` / `warning`）、以及 **「隐藏山地常驻低温」开关（默认开启，传 `excludeMountain=true`）**；
     - 每行显示 HKT 时间、站点名、指标中文名、检测器徽章、实测值 vs 基线值、Z/变化量及分级；点击任意事件行可直接跳转「单站脉搏 (`station`)」定位该站点。
  4. **HKT 日度站点汇总表**：
     - 支持切换指标与 `dayHkt`（来自 `availableDays`），表格展示站点名、日均、中位数（P50）、最高、最低、标准差与样本数，点击站点同样支持跳转「单站脉搏」。
- **CSV 导出**：`insights` 模式下点击顶部「导出 CSV」导出当前窗口的热岛指数序列（含 `ts_hkt,ts_utc,urban_mean,rural_mean,uhi_delta,hottest_entity_id,hottest_val,coolest_entity_id,coolest_val`）。

### 2.3 验收标准（P05-b DoD）
1. 后端：`cd java && ./mvnw verify` 全绿（0 failed / 0 skipped，`ModularityTests`、`AnalyticsControllerTests`、`AnalyticsIntegrationTests` 全通过）；
2. 前端：`cd web && npm run build` 0 errors 且 **0 >500 kB chunk 警告**；
3. 端到端真实数据联调（重启本机后端加载新 `/api/v1/analytics/*` 接口后）：
   - 控制台 `0` 报错，4 个 `/api/v1/analytics/*` 接口均 `200 OK`；
   - 切至「城市洞察」：热岛 KPI 与曲线正常渲染（与实库 `-0.59 °C` ～ `+3.65 °C` 一致）；异常面板默认隐藏山地站，切换关闭开关可看到大帽山等山地站记录，切换 `temporal_jump` 可看到短时突变事件；点击异常行可准确跳转「单站脉搏」；日度汇总切换日期/指标正常；刷新恢复 `?view=insights&window=...`；移动端 `390x844` 无横向溢出。
