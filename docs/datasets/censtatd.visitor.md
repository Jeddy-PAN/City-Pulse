# censtatd.visitor 访港旅客 / 港人出境

| 项目 | 内容 |
|---|---|
| dataset_id | `censtatd.visitor` |
| 状态 | draft（首批，设计中） |
| 发布机构 | 政府统计处（hk-censtatd）；访港旅客数据来源为旅发局 |
| CKAN 数据集 | **2 个**：`hk-censtatd-tablechart-650-80001`、`hk-censtatd-tablechart-650-80006` |
| 数据字典 | https://www.censtatd.gov.hk/datagovhk/WT_data_dict_en.pdf |
| 官方更新频率 | Monthly |
| 源站 | `censtatd`（docs/reference/sources.md） |
| 调研依据 | R01 §1「38 旅客统计」，样本 2026-12-11 |

---

## 1. 资源清单

| resource_id | 表 | URL |
|---|---|---|
| `censtatd.visitor.arrivals_by_region` | 650-80001 访港旅客（按国籍 / 地区） | https://www.censtatd.gov.hk/api/get.php?id=650-80001&lang=en&full_series=1 |
| `censtatd.visitor.resident_departures_by_cp` | 650-80006 港人出境（按口岸） | https://www.censtatd.gov.hk/api/get.php?id=650-80006&lang=en&full_series=1 |

**只登记 JSON**：CSV 下载链接返回的是 HTML 网页（状态码 200）。

## 2. 分类

| 维度 | 取值 | 依据 |
|---|---|---|
| shape | `statistic` | 月度 / 年度汇总 |
| publication | `cumulative` | `full_series=1` 每次返回全序列 |
| revisions | `possible` | 统计数据常会修订近几期；`sd_value` 可能是临时数 / 修订标记，未确认前按可能修订处理 |
| access | `static_file` | 固定 URL（查询参数固定，不需要展开模板） |
| backfill | `self_contained` | 一次请求即全部历史 |

## 3. 样本观察

| 项 | 结论 |
|---|---|
| 结构 | `header`（状态、标题、表注、来源、记录数）+ `dataSet`（长表） 【事实】 |
| 状态 | `header.status.code == 0` 表示成功 【事实】 |
| 长表字段 | 维度代码 + 维度描述、`freq`（M / Y）、`period`（YYYYMM / YYYY）、`sv`、`svDesc`、`figure`、`sd_value` 【事实】 |
| 650-80001 | 2004-01 ～ 2026-09，月度 + 年度，12 个地区，约 0.9 MB 【事实】 |
| 650-80006 | 2023-01 ～ 2026-10，月度 + 年度，17 个口岸（含代码，如 `SBCP`），约 0.2 MB 【事实】 |
| 标记 | `sd_value` 全为空（推测用于临时数 / 修订标记） 【事实 + 推断】 |
| 清洗 | 月度和年度混在一个数组；描述有尾随空格（如 `North Asia `） 【事实】 |
| 响应头 | 无 ETag、无 Last-Modified 【事实】 |

## 4. 采集计划及理由

| 项 | 计划 | 理由 |
|---|---|---|
| 日常 | 每天 10:00 HKT 一次 | 月度数据，每天检查一次成本低（0.2～0.9 MB）；内容不变只记"又看到一次" |
| 变化判断 | 只靠内容哈希 | 无条件请求头 |
| 校验 | `expect_content: json` + `$.header.status.code == 0` | 防止拿到 HTML 或错误响应 |
| 补数 | 不需要 | self_contained |

## 5. 映射要点（给 D04）

- 每个新版本**整份重新解析**并 upsert（`revisions: possible`）；
- 按 `freq` 拆开：`M` 进月度指标；`Y` 可以由月度汇总得到，是否单独入库待定（censtatd-Q1）；
- 维度描述去掉首尾空白；维度以**代码**为主键（`REGION`、`CONTROL_P`），描述作为标签；
- 650-80006 的口岸代码映射到口岸参考数据（docs/reference/control_points.md）；
- 指标示例：`visitor.arrivals`（按地区）、`border.resident_departures`（按口岸），粒度 month。

## 6. 覆盖范围

- 访港旅客：2004-01 起（月）；
- 港人出境：2023-01 起（月）。

## 7. 特殊情况

- 650-80006 表注：澳门码头 2020-02-04 至 2023-01-07 暂停旅检，期间为 0 不是缺数；
- 一个平台数据集对应 2 个 CKAN 数据集，`ckan_id` 写在资源上。

## 8. 配置草案

```yaml
dataset:
  id: censtatd.visitor
  provider: hk-censtatd
  title_en: Visitor statistics
  data_dictionary_url: https://www.censtatd.gov.hk/datagovhk/WT_data_dict_en.pdf
  status: draft

resources:
  - id: censtatd.visitor.arrivals_by_region
    ckan_id: hk-censtatd-tablechart-650-80001
    source: censtatd
    url: https://www.censtatd.gov.hk/api/get.php?id=650-80001&lang=en&full_series=1
    format: json
    classification: { shape: statistic, publication: cumulative, access: static_file, backfill: self_contained, revisions: possible }
    schedule: { cron: "0 0 10 * * *", tz: Asia/Hong_Kong }
    freshness: { expected_interval: 35d }
    validators:
      - { expect_content: json }
      - { json_path: "$.header.status.code", equals: 0 }
  - id: censtatd.visitor.resident_departures_by_cp
    ckan_id: hk-censtatd-tablechart-650-80006
    # 其余同上，id=650-80006
```

## 9. 待定问题

| 编号 | 问题 | 建议 |
|---|---|---|
| censtatd-Q1 | 年度数据（`freq=Y`）是否单独入库 | 不单独入库，由月度汇总；保留原始值用于核对 |
| censtatd-Q2 | `sd_value` 的含义 | 查数据字典确认 |

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 从 R01、D01 v0.5 §3.1 / §7.5、D02 v0.4 §3.1 / §5.2 迁出 |
| v0.2 | 2026-12-14 | RV01：`access` 改为 `static_file`；新增 `revisions: possible` 及处理方式 |
