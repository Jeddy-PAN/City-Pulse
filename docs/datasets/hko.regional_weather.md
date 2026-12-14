# hko.regional_weather 各区天气

| 项目 | 内容 |
|---|---|
| dataset_id | `hko.regional_weather` |
| 状态 | active（配置已落地：`datasets/hko.regional_weather/dataset.yaml`） |
| 发布机构 | 香港天文台（hk-hko） |
| CKAN 数据集 | **5 个**，每个要素一个（见 §1）；平台把它们聚合成一个数据集 |
| 官方更新频率 | Every 10 Minutes |
| 源站 | `hko`（docs/reference/sources.md） |
| 调研依据 | R01 §1「13 各区天气」，样本 2026-12-11 |

---

## 1. 资源清单

| resource_id | CKAN 数据集 | URL |
|---|---|---|
| `hko.regional_weather.temperature` | `hk-hko-rss-latest-one-minute-mean-air-temp` | https://data.weather.gov.hk/weatherAPI/hko_data/regional-weather/latest_1min_temperature.csv |
| `hko.regional_weather.humidity` | `hk-hko-rss-latest-one-minute-mean-rh` | https://data.weather.gov.hk/weatherAPI/hko_data/regional-weather/latest_1min_humidity.csv |
| `hko.regional_weather.wind` | `hk-hko-rss-latest-ten-minute-wind-info` | https://data.weather.gov.hk/weatherAPI/hko_data/regional-weather/latest_10min_wind.csv |
| `hko.regional_weather.pressure` | `hk-hko-rss-latest-one-minute-mean-sea-level-pressure` | https://data.weather.gov.hk/weatherAPI/hko_data/regional-weather/latest_1min_pressure.csv |
| `hko.regional_weather.visibility` | `hk-hko-rss-regional-weather-latest-10-min-mean-visibility` | https://data.weather.gov.hk/weatherAPI/opendata/opendata.php?dataType=LTMV&lang=en&rformat=csv |

前 4 个都有繁体（`_uc.csv`）和简体（`_sc.csv`）变体，只在需要中文站名时取 tc。

## 2. 分类

| 资源 | shape | publication | access | backfill | 依据 |
|---|---|---|---|---|---|
| 气温 / 湿度 / 风 / 气压 | `snapshot` | `overwrite` | `static_file` | `archive` | 每次只给最新一个时刻；固定 URL；存档 API 有版本 |
| 能见度 | `snapshot` | `overwrite` | `static_file` | **`none`** | 固定 URL（查询参数固定的动态接口）；存档里查不到 |

## 3. 样本观察

| 项 | 结论 |
|---|---|
| 时间 | 文件内 `Date time`（YYYYMMDDHHmm）= 观测时间；存档版本时间比观测时间晚约 8 分钟 【事实】 |
| 站点 | 各要素不同：气温 39、湿度 26、风 30、气压 12、能见度 4，彼此不完全重叠 【事实】 |
| 缺测 | 气温 `N/A`；风速 / 风向为空白；风向还有 `Calm`、`Variable` 【事实】 |
| 能见度 | 值带单位并加引号，如 `"30 km"` 【事实】 |
| 编码 | en 版无 BOM；tc 版和能见度有 BOM 【事实】 |
| schema | 2020、2023、2026 表头完全一致 【事实】 |
| 字典日期 | 气温 `20210519 → 20250312`；湿度 `20250226`；风 `20250109` 【事实】 |
| 存档起点 | 气温 2020-06-30；风在 2020-07-15 无存档、2023 年有；湿度、气压待确认 【事实】 |
| 存档重复 | 2023-07 气温月包 22,341 个文件，只有 4,454 个不同内容 【事实】 |
| 存档体积 | 气温月包：2020-07 约 3.4 MB，2023-07 约 18.9 MB；近期日包约 120 KB 【事实】 |
| 响应头 | 静态 CSV 有 ETag 和 Last-Modified 【事实】 |
| 空文件 | 2020-07 气温月包里每天 21:46～21:47 有一个只有表头的 68 字节 CSV，共 31 个 【事实】 |
| 包内结构 | 存档包内条目不按时间排序；早期月包有一个目录条目；2023-07 月包的字典文件名为 `2021-05-19-data-dictionary.pdf` 【事实】 |
| 存档时间 | 存档版本时间集中在每 10 分钟的第 8、9 分钟（2026-12-09：144 个里 138 个） 【事实】 |

## 4. 采集计划及理由

| 项 | 计划 | 理由 |
|---|---|---|
| 日常（5 个资源） | 每 10 分钟 | 与数据更新周期一致；合计约 720 次请求 / 天，每次约 1 KB |
| 能见度 | 每 10 分钟，**不得放宽** | 没有存档，错过就补不回来；改成每小时会丢约 5/6 的数据点 |
| 每日补齐（4 个要素） | 每晚下载昨天的日包，按哈希去重（D02 §4） | 补上实时轮询漏掉的版本；以后可放宽日常轮询到 1 小时，只影响实时性 |
| 首次补数 | **先补最近 1 年**，验证后再补全（原 D02-Q3） | 全量体积估算区间大 |
| 补数量 | 气温 2020-07 ～ 2026-11 约 77 个月包，0.5～1.5 GB；4 个要素合计约 1.5～4 GB | 只有 3 个月份的样本，先跑一个月修正 |

## 5. 映射要点（给 D04）

- 观测对象（`entity_id`）直接用站点名，暂不建气象站表（docs/reference/weather_stations.md）；
- 缺测值 `N/A` 和空白 → 空值，不当 0；
- 风向是方位文字（含 `Calm`、`Variable`），作为码表维度，不转成角度；
- 能见度去掉 ` km` 和引号后转数值，单位 km；
- 指标示例：`weather.temperature`（℃）、`weather.humidity`（%）、`weather.wind.speed` / `weather.wind.gust`（km/h）、`weather.pressure`（hPa）、`weather.visibility`（km），粒度 10min；
- 4 个要素的 3 个 schema 版本表头相同，共用一份映射。

## 6. 覆盖范围

- 气温：2020-06-30 起（存档）；
- 湿度、风、气压：各自存档起点（待确认）；
- 能见度：从平台上线当天起。

## 7. 特殊情况

- 一个平台数据集对应 5 个 CKAN 数据集，`ckan_id` 写在资源上（D01 §2.3）；
- 存档按约 2 分钟一版保存，但数据 10 分钟才变一次，解包后按哈希去重；
- 只含表头的空 CSV：live 拿到时隔离，存档里的登记为无效成员、不进时间线（快照型默认 `min_records: 1`，D02 §7、D03 §6.1）；
- 存档版本时间一般早于 live 抓取时间，每晚补齐时大多是"向前延伸"，不产生新版本（D03 §4.3）。

## 8. 配置草案

```yaml
dataset:
  id: hko.regional_weather
  provider: hk-hko
  title_en: Regional weather in Hong Kong
  status: draft

resources:
  - id: hko.regional_weather.temperature
    ckan_id: hk-hko-rss-latest-one-minute-mean-air-temp
    source: hko
    url: https://data.weather.gov.hk/weatherAPI/hko_data/regional-weather/latest_1min_temperature.csv
    data_dictionary_url: https://data.weather.gov.hk/weatherAPI/hko_data/regional-weather/HKO_open_data_temperature_Documentation.pdf
    format: csv
    classification: { shape: snapshot, publication: overwrite, access: static_file, backfill: archive }
    schedule: { every: 10m }
    freshness: { expected_interval: 10m }
    backfill: { via: datagovhk_archive, earliest: 2020-06-30 }
    validators: [ { expect_content: csv } ]
    schema_versions:
      - { effective_from: 2020-06-30, mapping: mappings/temperature.yaml }
      - { effective_from: 2021-05-19, mapping: mappings/temperature.yaml }
      - { effective_from: 2025-03-12, mapping: mappings/temperature.yaml }

  - id: hko.regional_weather.visibility
    ckan_id: hk-hko-rss-regional-weather-latest-10-min-mean-visibility
    source: hko
    url: https://data.weather.gov.hk/weatherAPI/opendata/opendata.php?dataType=LTMV&lang=en&rformat=csv
    format: csv
    classification: { shape: snapshot, publication: overwrite, access: static_file, backfill: none }
    schedule: { every: 10m }
    freshness: { expected_interval: 10m }
    validators: [ { expect_content: csv } ]
  # humidity / wind / pressure 与 temperature 同构
```

## 9. 待定问题

| 编号 | 问题 | 建议 |
|---|---|---|
| weather-Q1 | 其余要素（日照、草温、紫外线等）是否纳入（原 D01-Q3） | 首批不纳入 |
| weather-Q2 | 湿度、风、气压的存档起点 | 首次补数前按月二分查询 |

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 从 R01、D01 v0.5 §3.1 / §7.3 / §10、D02 v0.4 §3.1 / §5.2 / §9.5 / §14 迁出 |
| v0.2 | 2026-12-14 | RV01：能见度 `access` 改为 `static_file`；补充空文件、包内结构、存档时间的样本观察和处理方式 |
| v0.3 | 2026-12-14 | 状态改为 active；配置以 `datasets/hko.regional_weather/dataset.yaml` 为准；湿度 / 风 / 气压的存档起点暂按 2020-06-30 上限估计（weather-Q2） |
