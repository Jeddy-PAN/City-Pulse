# immd.daily_passenger 口岸每日出入境人次

| 项目 | 内容 |
|---|---|
| dataset_id | `immd.daily_passenger` |
| 状态 | draft（首批，设计中） |
| 发布机构 | 入境事务处（hk-immd） |
| CKAN 数据集 | `hk-immd-set5-statistics-daily-passenger-traffic` |
| 数据字典 | https://www.immd.gov.hk/opendata/eng/transport/immigration_clearance/data_specification_for_statistics_on_daily_passenger_traffic.pdf |
| 官方更新频率 | Daily |
| 源站 | `immd`（docs/reference/sources.md） |
| 调研依据 | R01 §1「12 口岸每日出入境人次」，样本 2026-12-11 |

---

## 1. 资源清单

| resource_id | 说明 | URL |
|---|---|---|
| `immd.daily_passenger.main` | 英文版，取数值 | https://www.immd.gov.hk/opendata/eng/transport/immigration_clearance/statistics_on_daily_passenger_traffic.csv |
| （变体 tc） | 繁体版，只取中文标签 | https://www.immd.gov.hk/opendata/hkt/transport/immigration_clearance/statistics_on_daily_passenger_traffic.csv |

## 2. 分类

| 维度 | 取值 | 依据 |
|---|---|---|
| shape | `statistic` 统计 | 按日、口岸、方向汇总的人次 |
| publication | `cumulative` 累积全量 | 每天重发整个文件；对比存档，相邻两天的文件前者是后者的前缀 |
| revisions | `none` | 两种对比都满足（D01 §3.1）：① 相邻两天——2021-06 月包里相邻两天的文件，前者是后者的前缀；② 长跨度——2021-06 存档与 2026-12 当前文件逐行对比，0 行被修订。处理层增量解析前仍要做前缀断言 |
| access | `static_file` | 固定 URL |
| backfill | `self_contained` | 当前文件包含 2021-01-01 起的全部历史 |

## 3. 样本观察

| 项 | 结论 |
|---|---|
| 编码 | en、tc 都是 UTF-8 带 BOM（tc 不是 Big5） 【事实】 |
| 列 | `Date, Control Point, Arrival / Departure, Hong Kong Residents, Mainland Visitors, Other Visitors, Total` 【事实】 |
| 日期 | `DD-MM-YYYY` 【事实】 |
| 规模 | 64,182 行（2021-01-01 ～ 2026-12-10），每天 28～32 行，约 3.4 MB 【事实】 |
| 修订 | 2021-06 存档与当前文件逐行对比，0 行被修订 → **只追加** 【事实】 |
| 格式漂移 | 当前文件每行末尾多一个逗号（多出空的第 8 列），2021 年的文件没有 【事实】 |
| 更新时间 | Last-Modified 约 09:00 HKT；存档版本约 10:30 HKT；无 ETag 【事实】 |
| 字典日期 | 存档返回 `20210101`、`20240418` 【事实】 |

## 4. 采集计划及理由

| 项 | 计划 | 理由 |
|---|---|---|
| 日常 | 每天 09:30～12:30 HKT 每小时一次，拿到新内容后当天停止 | 发布约 09:00，留出延迟余量 |
| 变化判断 | `If-Modified-Since` + 内容哈希 | 有 Last-Modified，无 ETag |
| 补数 | 不需要，最新一份即全部历史 | self_contained |
| 增量处理 | 处理层只解析比上一份多出来的行 | `revisions: none`（只追加，无修订） |
| tc 变体 | 每周一次（D01 §2.3 默认） | 只取中文标签；每次约 3 MB，不需要每天抓 |

## 5. 映射要点（给 D04）

```yaml
# mappings/main.yaml（两个 schema 版本共用：规范化后表头相同）
header_fingerprint: sha256:...
columns:
  Date:                 { as: obs_date, type: date, format: dd-MM-yyyy }
  Control Point:        { as: control_point, ref: control_point }
  Arrival / Departure:  { as: direction, codes: { Arrival: in, Departure: out } }
  Hong Kong Residents:  { as: hk_residents, type: int }
  Mainland Visitors:    { as: mainland_visitors, type: int }
  Other Visitors:       { as: other_visitors, type: int }
  Total:                { as: total, type: int }
metrics:
  - { id: border.passengers, value: total, dims: [control_point, direction], grain: day }
  - { id: border.passengers.hk_residents, value: hk_residents, dims: [control_point, direction], grain: day }
  - { id: border.passengers.mainland_visitors, value: mainland_visitors, dims: [control_point, direction], grain: day }
  - { id: border.passengers.other_visitors, value: other_visitors, dims: [control_point, direction], grain: day }
```

- 口岸名称通过参考数据别名解析，**名称会随时间变化**（见 §7）；
- 行尾空列在规范化时去掉，不算 schema 变化（D01 §5.2）。

## 6. 覆盖范围

2021-01-01 起，日粒度。

## 7. 特殊情况

| 原始名称 | 有效期 | 解析到 |
|---|---|---|
| `Macau Ferry Terminal` | ～ 2025-12-31 | `CP_MACAO_FERRY` |
| `Macao Ferry Terminal` | 2026-01-01 ～ | `CP_MACAO_FERRY` |
| `Lok Ma Chau` | ～ 2026-10-11 | `CP_HUANGGANG` |
| `Huanggang` | 2026-10-12 ～ | `CP_HUANGGANG` |

完整口岸别名见 docs/reference/control_points.md。

## 8. 配置草案

```yaml
dataset:
  id: immd.daily_passenger
  ckan_id: hk-immd-set5-statistics-daily-passenger-traffic
  provider: hk-immd
  title_en: Statistics on Daily Passenger Traffic
  data_dictionary_url: https://www.immd.gov.hk/opendata/eng/transport/immigration_clearance/data_specification_for_statistics_on_daily_passenger_traffic.pdf
  status: draft

resources:
  - id: immd.daily_passenger.main
    source: immd
    url: https://www.immd.gov.hk/opendata/eng/transport/immigration_clearance/statistics_on_daily_passenger_traffic.csv
    variants:
      en: { primary: true }
      tc: { url: https://www.immd.gov.hk/opendata/hkt/transport/immigration_clearance/statistics_on_daily_passenger_traffic.csv, labels_only: true }
    format: csv
    encoding: utf-8
    classification: { shape: statistic, publication: cumulative, access: static_file, backfill: self_contained, revisions: none }
    schedule: { cron: "0 30 9-12 * * *", tz: Asia/Hong_Kong, stop_after_new_content: daily }
    freshness: { expected_interval: 1d }
    validators: [ { expect_content: csv } ]
    schema_versions:
      - { effective_from: 2021-01-01, mapping: mappings/main.yaml }
      - { effective_from: 2024-04-18, mapping: mappings/main.yaml }
```

> `stop_after_new_content` 是本数据集提出的新配置项，归入 D02 §5.2 第 3 条的通用规则。

## 9. 待定问题

无。

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 从 R01、D01 v0.5 §3.1 / §7.2 / §7.6 / §8.1、D02 v0.4 §3.1 / §5.2 迁出 |
| v0.2 | 2026-12-14 | RV01：新增 `revisions: none` 及依据；tc 变体改为每周抓取 |
| v0.3 | 2026-12-14 | RV02 #4.1：`revisions: none` 的依据按两种对比写明 |
