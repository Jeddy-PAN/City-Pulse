# immd.daily_passenger 口岸每日出入境人次

| 项目 | 内容 |
|---|---|
| dataset_id | `immd.daily_passenger` |
| 状态 | **active（v1.2，P07-a 后端 + P07-b 前端看板 + P07-c Python 衍生与跨领域分析全链路落地）** |
| 发布机构 | 入境事务处（hk-immd） |
| CKAN 数据集 | `hk-immd-set5-statistics-daily-passenger-traffic` |
| 数据字典 | https://www.immd.gov.hk/opendata/eng/transport/immigration_clearance/data_specification_for_statistics_on_daily_passenger_traffic.pdf |
| 官方更新频率 | Daily |
| 源站 | `immd`（见 `docs/reference/sources.md`） |
| 调研依据 | R01 §1「12 口岸每日出入境人次」，样本 2026-12-11 |

---

## 1. 资源清单

所有资源 URL、调度与校验规则以已落盘配置 [datasets/immd.daily_passenger/dataset.yaml](../../datasets/immd.daily_passenger/dataset.yaml) 为准。

| resource_id | CKAN 数据集 | 映射配置 | 变体说明 |
|---|---|---|---|
| `immd.daily_passenger.main` | `hk-immd-set5-statistics-daily-passenger-traffic` | `mappings/main.yaml` | `en` 主变体（取数值）；`tc` 繁体变体（每周抓一次，仅作标签参考） |

## 2. 分类

| 维度 | 取值 | 依据 |
|---|---|---|
| `shape` | `statistic` | 按日、口岸、出入境方向汇总的人次统计 |
| `publication` | `cumulative` | 每天重发整个历史累积文件；相邻两天前者为后者前缀 |
| `revisions` | `none` | 相邻两天与跨年（2021-06 vs 2026-12）逐行对比均为 0 修订，只追加 |
| `access` | `static_file` | 固定 URL |
| `backfill` | `self_contained` | 单份最新文件即包含 2021-01-01 起的全部历史，无需对接存档 API |

## 3. 样本观察

| 项 | 结论 |
|---|---|
| 编码 | `en`、`tc` 均为 UTF-8 带 BOM（`CsvParser` 自动剥离 BOM） 【事实】 |
| 表头列 | `Date, Control Point, Arrival / Departure, Hong Kong Residents, Mainland Visitors, Other Visitors, Total` 【事实】 |
| 日期格式 | `dd-MM-yyyy`（如 `01-01-2021`） 【事实】 |
| 规模 | 约 64,182+ 行（2021-01-01 至今），每天约 28～32 行（14～16 口岸 × 2 方向），约 3.4 MB 【事实】 |
| 格式漂移 | 当前文件每行末尾多 1 个逗号（空第 8 列），2021 年版本没有；按表头索引取值天然免疫 【事实】 |
| 更新时间 | `Last-Modified` 约 09:00 HKT，无 ETag 【事实】 |

## 4. 采集与补数策略

| 项 | 策略 | 理由 |
|---|---|---|
| 日常调度（`en`） | `cron: "0 30 9-12 * * *"`，`tz: Asia/Hong_Kong`，`stop_after_new_content: daily` | 官方约 09:00 发布；09:30～12:30 每小时探测一次，拿到新内容当天停抓 |
| 变化判断 | `If-Modified-Since` + 内容 SHA-256 哈希去重 | 有 `Last-Modified`，无 ETag |
| 补数 | `self_contained`（无需历史存档） | 首次拉取即落盘 2021-01-01 至今全量数据 |
| `tc` 变体 | 每周一 10:00 HKT 抓取一次（`labels_only: true`） | 单文件约 3 MB，仅需低频核对中文标签 |

## 5. 字段处理与映射契约（`mappings/main.yaml`）

处理层由 `ProcessService` 消费 `RawFileLanded`（仅处理主变体 `en`），由升级后的通用 `CsvMapper` 按声明式规范解码：

- **纯日期解析（`time.type: date`）**：读取 `"Date"` 列，按 `dd-MM-yyyy` + `Asia/Hong_Kong` 转为当日 `00:00:00 HKT` 对应的 UTC `Instant`，粒度 `DAY`。
- **实体解析与别名归一化（`entity.aliases`）**：读取 `"Control Point"` 列，`entity.type = control_point`；通过 `aliases` 将历史更名统一归并，保证 2021～2026 序列连续：
  - `"Macau Ferry Terminal"` → `"Macao Ferry Terminal"`
  - `"Lok Ma Chau"` → `"Huanggang"`
  - 生成 `entity_id = "control_point:<规范口岸名>"`（如 `control_point:Airport`、`control_point:Lo Wu`、`control_point:Huanggang`）。
- **维度拆指标（`split_by`）**：读取 `"Arrival / Departure"` 列，映射 `{ "Arrival": "arrival", "Departure": "departure" }`，将 `{split}` 替换进每条 `metric_id` 模板，彻底避免同日同口岸入境/出境两条记录在 `core.observation` 主键上冲突覆盖。
- **缺测与数值容错**：`missing_values: ["N/A", "-", ""]`（命中即跳过，严禁填 0）；解析数值前自动去除千分位逗号 `,`；忽略文件尾部空行与行尾多余空列。

| 源 CSV 数值列 | 拆分后 `metric_id`（`{split}` ∈ `arrival`, `departure`） | 单位 `unit` | 说明 |
|---|---|---|---|
| `Total` | `border.passengers.{split}.total` | `persons` | 口岸总入境 / 总出境人次 |
| `Hong Kong Residents` | `border.passengers.{split}.hk_residents` | `persons` | 香港居民入境 / 出境人次 |
| `Mainland Visitors` | `border.passengers.{split}.mainland_visitors` | `persons` | 内地访客入境 / 出境人次 |
| `Other Visitors` | `border.passengers.{split}.other_visitors` | `persons` | 其他访客入境 / 出境人次 |

## 6. 核心层数据模型落地（`core.*`）

1. **`core.metric`（8 条指标）**：`border.passengers.{arrival,departure}.{total,hk_residents,mainland_visitors,other_visitors}`，均绑定 `dataset_id = 'immd.daily_passenger'`、`grain = 'DAY'`、`unit = 'persons'`。
2. **`core.entity`（口岸实体）**：`entity_type = 'control_point'`，约 16 个活跃口岸实体（归一化后历史与当前连续，如 `control_point:Airport`、`control_point:Lo Wu`、`control_point:Lok Ma Chau Spur Line`、`control_point:Shenzhen Bay`、`control_point:Express Rail Link West Kowloon`、`control_point:Hong Kong-Zhuhai-Macao Bridge`、`control_point:Huanggang` 等）。
3. **`core.observation`（TimescaleDB 超表）**：
   - 主键 `(metric_id, entity_id, ts, grain)`，同一口岸、同一 HKT 日、同一方向与客群唯一；
   - 单次全量文件约 6.4 万行 × 4 数值列 ≈ 25.6 万观测点，`CoreRepository.upsertObservations` 按每批 `5,000` 条分片批量 upsert，保证幂等且低内存占用。

## 7. 衍生分析层规则（已落地 P07-c，`python/` → `mart.*`）

- 已通过 Flyway `V8__mart_border.sql`（`mart.border_daily_flow` + `mart.border_summary_metric`）与 `python/src/citypulse_analytics/jobs/border_flow.py` 落地，并注册进 `ALL_JOBS`（默认随 `citypulse-analytics run` 执行）：
  - **全港日汇总与 7 日滚动均值**：按 HKT 自然日聚合 16 口岸出入境、净流量、三类客群、最繁忙口岸及 7 日滚动均值；
  - **工作日 vs 周末节律（`weekday_vs_weekend_90d`）**：近 90 天工作日与周末日均对比及周末溢价 `%`；
  - **皇岗口岸升级前后对比（`huanggang_upgrade`）**：以 `2026-10-12` 为界，对比合并后 `control_point:Huanggang` 升级前 60 天 vs 升级后日均总客流及港人/内地访客增幅；
  - **天气 × 客流跨领域关联（`weather_impact`）**：SQL 按 HKT 日聚合 `weather.temperature` / `weather.wind.gust` / `weather.visibility`，标注 `normal|hot|windy|low_vis|adverse|unknown`，对比正常与恶劣天气日全港与机场日均客流。

## 8. 服务层与应用层消费（Query API + `web/`）

- **已复用与新增只读 API**：
  - `GET /api/v1/metrics`（自动返回新增 8 条 `border.passengers.*` 指标）
  - `GET /api/v1/entities?type=control_point`（返回 16 个归一化口岸）
  - `GET /api/v1/latest?metric=border.passengers.arrival.total&grain=DAY`（返回最近一天全港各口岸入境人次快照）
  - `GET /api/v1/observations?metric=border.passengers.arrival.total&grain=DAY&from=...&to=...`（返回任意历史区间日度序列）
  - `GET /api/v1/analytics/border-insights?days=90`（P07-c 新增，返回 `mart.border_daily_flow`、`mart.border_summary_metric` 与最新 `border_flow` 运行元数据）
- **已落地前端看板（P07-b + P07-c）**：
  - 顶层双领域切换（`web/src/App.tsx` + `web/src/lib/urlState.ts`，`?domain=border&brange=<30d|90d|1y|all>[&cp=<entityId>]`），气象领域严格按 `datasetId === 'hko.regional_weather'` 隔离 6 指标；
  - 独立看板 `web/src/components/BorderFlowView.tsx` + `web/src/data/hkControlPoints.ts`（16 口岸中英映射与通道徽章），提供 4 张 KPI 卡片、ECharts `LineChart` 出入境趋势与单口岸客群构成切换（`all` 按年分片拉取防 `limit=10000` 截断）、16 口岸排行占比表、底部 3 张「口岸深度洞察（Python 衍生分析）」纯 Tailwind 卡片，以及 `web/src/lib/csv.ts` 的 `city-pulse_border_<brange>.csv` 导出。

## 9. 覆盖范围与特殊情况

- 覆盖 2021-01-01 至今全部日度统计（持续每日自动追加）。
- 已知口岸更名：`Macau Ferry Terminal` → `Macao Ferry Terminal`（2026-01-01）、`Lok Ma Chau` → `Huanggang`（2026-10-12），均通过 `mappings/main.yaml` 的 `entity.aliases` 统一合并；`Lok Ma Chau Spur Line`（落马洲支线 / 福田口岸）为独立口岸，不与 `Lok Ma Chau` 混淆。

## 10. 落盘配置文件清单

- 注册与调度：`datasets/immd.daily_passenger/dataset.yaml`
- 字段映射：`datasets/immd.daily_passenger/mappings/main.yaml`
- 口岸主数据参考：`docs/reference/control_points.md`

## 11. 待定问题

| 编号 | 问题 | 建议 |
|---|---|---|
| immd-Q1 | 是否在未来对 `revisions: none` 做增量行解析（仅读新增行） | V1 全量 25.6 万点分片 upsert 仅需数秒且完全幂等，先保持全量幂等解析，后续文件超百万行时再引入增量前缀优化 |

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 从 R01、D01、D02 迁出初稿 |
| v0.2 | 2026-12-14 | RV01：新增 `revisions: none` 及依据；tc 变体改为每周抓取 |
| v0.3 | 2026-12-14 | RV02 #4.1：`revisions: none` 的依据按两种对比写明 |
| v1.0 | 2026-12-17 | 按新 11 节全链路模板定稿：补齐 §5 声明式字段映射与 `split_by`/别名契约、§6 8 指标与 `DAY` 粒度落表模型、§7 P07-c 分析规划与 §8 API 消费说明 |
| v1.1 | 2026-12-17 | 回写 P07-a 后端落地状态与 P07-b 前端双领域隔离及 `BorderFlowView` 看板实现 |
| v1.2 | 2026-12-17 | 回写 P07-c Flyway `V8`、Python `border_flow` 跨领域分析、`/api/v1/analytics/border-insights` 与前端 3 张深度洞察卡片落地状态 |
