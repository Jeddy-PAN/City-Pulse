# hko.regional_weather 各区天气

| 项目 | 内容 |
|---|---|
| dataset_id | `hko.regional_weather` |
| 状态 | **active（v1.0 全链路落地）** |
| 发布机构 | 香港天文台（hk-hko） |
| CKAN 数据集 | **5 个**，每个要素一个（见 §1）；平台把它们聚合成一个数据集 |
| 官方更新频率 | Every 10 Minutes |
| 源站 | `hko`（见 `docs/reference/sources.md`） |
| 调研依据 | R01 §1「13 各区天气」，样本 2026-12-11；已通过 P01～P06 端到端落地验证 |

---

## 1. 资源清单

所有资源 URL、调度与校验规则以已落盘配置 [datasets/hko.regional_weather/dataset.yaml](../../datasets/hko.regional_weather/dataset.yaml) 为准。

| resource_id | CKAN 数据集 | 映射配置 | 变体说明 |
|---|---|---|---|
| `hko.regional_weather.temperature` | `hk-hko-rss-latest-one-minute-mean-air-temp` | `mappings/temperature.yaml` | `en` 主变体；`tc` / `sc` 可选中文站名 |
| `hko.regional_weather.humidity` | `hk-hko-rss-latest-one-minute-mean-rh` | `mappings/humidity.yaml` | 同上 |
| `hko.regional_weather.wind` | `hk-hko-rss-latest-ten-minute-wind-info` | `mappings/wind.yaml` | 同上（单文件拆出风速 + 阵风 2 个指标） |
| `hko.regional_weather.pressure` | `hk-hko-rss-latest-one-minute-mean-sea-level-pressure` | `mappings/pressure.yaml` | 同上 |
| `hko.regional_weather.visibility` | `hk-hko-rss-regional-weather-latest-10-min-mean-visibility` | `mappings/visibility.yaml` | 仅 `en`（固定查询参数动态 CSV 接口） |

## 2. 分类

| 资源 | shape | publication | access | backfill | 依据 |
|---|---|---|---|---|---|
| 气温 / 湿度 / 风 / 气压 | `snapshot` | `overwrite` | `static_file` | `archive` | 每次只给最新一个时刻；固定 URL；DATA.GOV.HK 历史存档有版本 |
| 能见度 | `snapshot` | `overwrite` | `static_file` | **`none`** | 查询参数固定的 CSV 接口；历史存档中查不到 |

## 3. 样本观察

| 项 | 结论 |
|---|---|
| 时间 | 文件内 `Date time`（`yyyyMMddHHmm`，HKT）= 观测时间；存档版本时间比观测时间晚约 8 分钟 【事实】 |
| 站点 | 各要素覆盖站点数不同：气温 39、湿度 26、风 30、气压 12、能见度 4，实库去重后共 52 个独立站点 【事实】 |
| 缺测 | 气温 `N/A`；风速 / 风向为空白或 `-`；风向含 `Calm`、`Variable` 【事实】 |
| 能见度 | 数值带单位且加引号，如 `"30 km"` 【事实】 |
| 编码 | `en` 版无 BOM；`tc` 版和能见度有 UTF-8 BOM（`CsvParser` 自动剥离） 【事实】 |
| schema | 2020、2023、2026 表头完全一致 【事实】 |
| 存档空文件 | 早期月包存在仅含表头的 68 字节 CSV；`min_records: 1` 将其隔离/记为无效成员，不进时间线 【事实】 |
| 存档重复 | 存档约每 2 分钟一版，但数据 10 分钟更新一次，解包后由 `rawstore` 按 SHA-256 去重 【事实】 |

## 4. 采集与补数策略

| 项 | 策略 | 理由 |
|---|---|---|
| 日常轮询（5 个资源） | 每 10 分钟一次 | 与发布周期一致；合计约 720 次请求/天，每次约 1 KB |
| 能见度 | 每 10 分钟，**不得放宽** | 无历史存档，漏抓即永久缺失 |
| 夜间补齐（4 个有存档要素） | 每晚 HKT 02:00 拉取昨日日包，按哈希去重 | 兜底补齐实时轮询漏掉的版本 |
| 首次补数 | 先补近期窗口验证，再按需扩展历史月包（气温最早 2020-06-30） | 控制首次体积与校验成本 |

## 5. 字段处理与映射契约（已落地 `mappings/*.yaml`）

处理层由 `ProcessService` 消费 `RawFileLanded` / `RawBundleLanded`（仅处理主变体 `en`），按以下声明式规则经 `CsvMapper` 解码：

- **时间解析**：统一读取列 `"Date time"`，按 `yyyyMMddHHmm` + `Asia/Hong_Kong` 解析并转 UTC `Instant`，粒度统一为 `MIN_10`。
- **实体解析**：统一读取列 `"Automatic Weather Station"`，`entity.type = weather_station`，生成 `entity_id = "weather_station:<站名>"`。
- **缺测规则**：`missing_values: ["N/A", "-", ""]`；命中缺测时**直接跳过该指标点，严禁填 `0`**。
- **特殊清洗与附加属性**：
  - 能见度：`strip_suffix: " km"`，剥离单位后缀后再解析浮点数；
  - 风向：不转数值角度，保留原始方位文字（含 `Calm`、`Variable`）写入观测点的 `attrs.wind_direction`（缺测时不写该键）。

| 映射文件 | 源 CSV 数值列 | 目标 `metric_id` | 单位 `unit` | 清洗 / `attrs` |
|---|---|---|---|---|
| `temperature.yaml` | `Air Temperature(degree Celsius)` | `weather.temperature` | `degC` | 标准浮点 |
| `humidity.yaml` | `Relative Humidity(percent)` | `weather.humidity` | `%` | 标准浮点 |
| `wind.yaml` | `10-Minute Mean Speed(km/hour)` | `weather.wind.speed` | `km/h` | `attrs.wind_direction` ← `10-Minute Mean Wind Direction(Compass points)` |
| `wind.yaml` | `10-Minute Maximum Gust(km/hour)` | `weather.wind.gust` | `km/h` | 同上 |
| `pressure.yaml` | `Mean Sea Level Pressure(hPa)` | `weather.pressure` | `hPa` | 标准浮点 |
| `visibility.yaml` | `10 minute mean visibility` | `weather.visibility` | `km` | `strip_suffix: " km"` |

## 6. 核心层数据模型落地（`core.*`）

1. **`core.metric`（6 条指标）**：`weather.temperature`、`weather.humidity`、`weather.wind.speed`、`weather.wind.gust`、`weather.pressure`、`weather.visibility`，全部绑定 `dataset_id = 'hko.regional_weather'`、`grain = 'MIN_10'`。
2. **`core.entity`（实库 52 站）**：`entity_type = 'weather_station'`，`entity_id = 'weather_station:<CSV 原始英文站名>'`（如 `weather_station:HK Observatory`、`weather_station:Chek Lap Kok`）。地理坐标暂由前端静态参考表 `web/src/data/hkWeatherStations.ts`（65 站官方 WGS84 坐标，实库 52/52 = 100% 命中）提供，详见 [docs/reference/weather_stations.md](../reference/weather_stations.md)。
3. **`core.observation`（TimescaleDB 超表）**：
   - 主键 `(metric_id, entity_id, ts, grain)`，每个气象站在同一 10 分钟时刻的同一指标至多 1 条记录，幂等 `ON CONFLICT DO UPDATE`；
   - `ts` 以 UTC `OffsetDateTime` 绑定存储，查询一律采用半开区间 `[from, to)`；
   - 批量写入维度表前按主键排序（`TreeMap`）防止并发死锁。

## 7. 衍生分析层规则（`python/` → `mart.*`）

由 `python/`（`citypulse-analytics`，容器 `--profile full` 下默认每 30 分钟跑 `--window 7d`）只读 `core.observation`、幂等写入 `mart.*`（Flyway `V7__mart.sql`）：

### 7.1 HKT 自然日站点汇总（`mart.station_daily_summary`）
- 覆盖全部 6 个天气指标，按 `Asia/Hong_Kong` 自然日（`day_hkt`）聚合各站 `sample_count`、`mean_val`、`min_val`、`max_val`、`p50_val`、`stddev_val`（单样本行 `stddev_val = NULL`）。

### 7.2 香港城市热岛指数 UHI（`mart.urban_heat_island`）
- 仅基于 `weather.temperature`（`MIN_10`），剔除高海拔山地站，计算 $\Delta T = \text{urban\_mean} - \text{rural\_mean}$，同时记录全港该时刻最高/最低站与分组站点数（任一组少于 `min_group_size = 3` 站时跳过该时刻）。
- **市区组（`URBAN_STATIONS`，9 站）**：`HK Observatory`（含别名 `Hong Kong Observatory`）、`King's Park`、`Sham Shui Po`、`Kwun Tong`、`Kowloon City`、`Wong Tai Sin`、`Happy Valley`、`HK Park`（含别名 `Hong Kong Park`）。
- **低海拔郊区组（`RURAL_STATIONS`，7 站）**：`Ta Kwu Ling`、`Lau Fau Shan`、`Shek Kong`、`Wetland Park`、`Tai Lung`、`Pak Tam Chung`、`Sai Kung`。

### 7.3 时空异常检测（`mart.anomaly_event`）
- **空间横截面离群（`spatial_mad`）**：同一 `(metric_id, ts)` 至少 `5` 个有效站点时计算鲁棒 Z 分数 $z = 0.6745 \times (x - \text{median}) / \text{MAD}$，阈值 `|z| >= 3.5` 为 `warning`、`>= 5.0` 为 `critical`。
  - **山地常驻低温降噪标签**：当 `metric_id = 'weather.temperature'` 且站点属于 `MOUNTAIN_STATIONS`（`Tai Mo Shan`、`Ngong Ping`、`Tate's Cairn`、`The Peak`）时，在 `details` JSONB 中写入 `station_tag = "mountain"`，供查询层 `excludeMountain=true` 过滤（不误杀山地站真实的 `temporal_jump` 突变）。
- **单站短时突变（`temporal_jump`）**：对比过去 `60` 分钟（至少 `3` 个历史点）的中位数，按绝对变化量分级（`z_score = delta / warning_threshold`）：

| `metric_id` | `warning` 阈值 | `critical` 阈值 | 单位 |
|---|---|---|---|
| `weather.temperature` | `3.0` | `5.0` | `°C` |
| `weather.humidity` | `20.0` | `35.0` | `%` |
| `weather.wind.speed` | `15.0` | `25.0` | `km/h` |
| `weather.wind.gust` | `20.0` | `35.0` | `km/h` |
| `weather.pressure` | `3.0` | `6.0` | `hPa` |
| `weather.visibility` | `15.0` | `25.0` | `km` |

## 8. 服务层与应用层消费（Query API + `web/`）

### 8.1 API 消费关系（见 `docs/D08-query-api.md` v0.3）
- **核心观测**：`GET /api/v1/metrics`、`GET /api/v1/entities?type=weather_station`、`GET /api/v1/latest?metric=...`、`GET /api/v1/observations?metric=...&entity=...&from=...&to=...`。
- **衍生洞察**：`GET /api/v1/analytics/uhi`、`GET /api/v1/analytics/anomalies?excludeMountain=true`、`GET /api/v1/analytics/daily-summary?metric=...`、`GET /api/v1/analytics/runs`。

### 8.2 前端 4 个视图（`web/src/`）
| 视图（`view` 参数） | 核心组件 | 展示内容与交互 | CSV 导出 |
|---|---|---|---|
| **全港对比 (`overview`)** | `KpiGrid`、`WeatherChart`、`StationRanking` | 单指标全港极值/均值 KPI、最多 8 站多折线对比（`24h`/`3d`/`7d`）、全港实时排行与快速勾选 | 当前所选站点时序观测（UTF-8 BOM） |
| **全港地图 (`map`)** | `StationMapView` | 18 区 WGS84 底图 + 65 站坐标散点热力着色、悬停/点击站点详情卡片、直达单站脉搏或加入全港对比 | 当前指标全港最新快照 |
| **单站脉搏 (`station`)** | `StationPulseView` | 单站 6 指标 3 联图（温湿度 / 风速阵风 / 气压能见度），`echarts.connect` 联动缩放与十字准星 | 该站 6 指标合并时序 |
| **城市洞察 (`insights`)** | `InsightsView` | 4 项 UHI/异常/运行 KPI、UHI 双轴折线图、异常事件时间线（默认勾选隐藏山地常驻低温，点击行直达单站脉搏）、HKT 日度汇总表 | 当前窗口 UHI 序列（含最高/最低站） |

## 9. 覆盖范围与特殊情况

- 气温存档最早 2020-06-30；湿度/风/气压按需回补；能见度无官方存档，从本平台启用实时抓取起累积。
- 存档版本时间通常早于 live 抓取时间，夜间日包补齐大多为「向前延伸」；空表头 CSV 由 `min_records: 1` 拦截隔离。

## 10. 落盘配置文件清单

- 注册与调度：`datasets/hko.regional_weather/dataset.yaml`
- 字段映射：`datasets/hko.regional_weather/mappings/{temperature,humidity,wind,pressure,visibility}.yaml`
- 静态坐标参考表：`web/src/data/hkWeatherStations.ts`（65 站）与 `web/src/data/hk-districts.geo.json`（香港 18 区边界）

## 11. 待定问题

| 编号 | 问题 | 建议 |
|---|---|---|
| weather-Q1 | 其余要素（日照、草温、紫外线等）是否纳入 | 首批不纳入；后续只需新增资源 + 映射 YAML 即可平滑扩展 |
| weather-Q2 | 气象站坐标是否回灌数据库 `core.entity.geom` | 待需要 PostGIS 空间聚合或跨数据集地理关联时再落库 |

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 从 R01、D01、D02 迁出初稿 |
| v0.2 | 2026-12-14 | RV01：能见度 `access` 改为 `static_file`；补充空文件、包内结构、存档时间观察 |
| v0.3 | 2026-12-14 | 状态改为 active；配置以 `datasets/hko.regional_weather/dataset.yaml` 为准 |
| v1.0 | 2026-12-17 | 全链路落地定稿：补齐 §5 实际字段映射契约、§6 `core.*` 数据模型、§7 `mart.*` 衍生分析规则与阈值、§8 API 与前端 4 视角消费，作为后续数据集文档样板 |
