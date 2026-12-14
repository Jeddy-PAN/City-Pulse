# aahk.flight 航班信息

| 项目 | 内容 |
|---|---|
| dataset_id | `aahk.flight` |
| 状态 | draft（首批，设计中） |
| 发布机构 | 香港机场管理局（aahk） |
| CKAN 数据集 | `aahk-team1-flight-info` |
| 数据字典 | https://www.hongkongairport.com/iwov-resources/misc/opendata/Flight_Information_DataSpec_en.pdf |
| 官方更新频率 | Daily (updated to previous calendar day) |
| 源站 | `aahk`（docs/reference/sources.md） |
| 调研依据 | R01 §1「11 航班信息」，样本 2026-12-11 |

---

## 1. 资源清单

同一个 API，用 `arrival` / `cargo` 两个参数组合成 4 个资源：

| resource_id | arrival | cargo |
|---|---|---|
| `aahk.flight.passenger_arrival` | true | false |
| `aahk.flight.passenger_departure` | false | false |
| `aahk.flight.cargo_arrival` | true | true |
| `aahk.flight.cargo_departure` | false | true |

URL 模板：`https://www.hongkongairport.com/flightinfo-rest/rest/flights/past?date={date}&lang=en&arrival=<bool>&cargo=<bool>`

## 2. 分类

| 维度 | 取值 | 依据 |
|---|---|---|
| shape | `record` 明细 | 每条是一个独立航班，不是状态或汇总 |
| publication | `partitioned` 按日期分区 | 必须带 `date` 参数，每个日期一份 |
| access | `param_api` | URL 带参数 |
| backfill | `api_window` | 没有 data.gov.hk 存档；API 本身可查 D-91 到 D+14 |

## 3. 样本观察

| 项 | 结论 |
|---|---|
| 可查范围 | **D-91 到 D+14**，超出返回 400，错误信息里直接写明范围 【事实】 |
| 响应结构 | 数组，按日期分块，每块有 `date`、`arrival`、`cargo`、`list`、`lastUpdatedTime`。除请求日外**可能**带相邻日期的跨日航班块：D-1 请求返回 2～4 块（货运到港还出现 D-2）；更早日期的请求只返回 1 块 【事实】 |
| 客运到港字段 | `time`、`flight[]`、`status`、`statusCode`、`origin[]`、`baggage`、`hall`、`terminal`、`stand` 【事实】 |
| 客运离港字段 | `destination[]`、`terminal`、`aisle`、`gate` 等 【事实】 |
| 货运字段 | 比客运少（无行李转盘、机位等） 【事实】 |
| 代码共享 | `flight` 是数组；约 54% 的航班有多个航班号，最多 10 个 【事实】；第一个是实际承运航班 【推断】 |
| 状态 | `statusCode` 全为 null；`status` 是自由文本：`At gate HH:MM`、`Dep HH:MM`、`Est at HH:MM`、`Cancelled`，跨日时带 `(dd/mm/yyyy)` 【事实】 |
| 经停 | `origin` / `destination` 偶尔有 2 个机场 【事实】 |
| 规模 | 客运到港约 400～450 班 / 天，单次响应约 90 KB 【事实】 |
| 响应头 | 无 ETag、无 Last-Modified 【事实】 |

## 4. 采集计划及理由

| 项 | 计划 | 理由 |
|---|---|---|
| 日常 | 每天 06:00 HKT，抓 D-3、D-2、D-1 三个分区 × 4 个资源 = 12 次请求 | 数据更新到前一天；近几天的状态可能还在变 |
| 定稿 | 每个日期抓满 3 次后定稿（D02 §5.3） | 一个日期依次处于 D-1、D-2、D-3，正好 3 次 |
| 变化判断 | `hash_scope` 只取 `date == 请求日期` 的那块，并忽略 `lastUpdatedTime`；选出的块按规范化 JSON 计算（D02 §3.2） | 响应可能带相邻日期的块，且 `lastUpdatedTime` 每次都变，全文哈希不稳定 |
| 首次启用 | 一次性补 D-91 … D-1：91 × 4 = 364 次请求，按 0.5 rps 约 12 分钟 | 回溯上限 91 天 |
| 补数量 | < 50 MB | 单次约 20～95 KB |

## 5. 映射要点（给 D04）

- 只取 `date` 与请求日期相同的那一块，其余块忽略（这些跨日航班在各自日期的请求里也完整出现，样本已核对）；
- `flight[0]` 作为主航班号，其余作为代码共享列表存入属性；
- 解析 `status`：得到状态类别（到达 / 起飞 / 预计 / 取消）和实际时间；带 `(dd/mm/yyyy)` 时按该日期，否则按请求日期；
- `origin` / `destination` 多值时，第一个是始发 / 终到，其余为经停 【推断，待验证】；
- 机场本身作为口岸 `CP_AIRPORT` 的一个别名（`HKG`），用于和口岸人次对齐（docs/reference/control_points.md）；
- 汇总指标示例：每小时到港 / 离港航班数，按来源地、航空公司分组。

## 6. 覆盖范围

- 平台能拿到的最早日期 = **上线当天往前 91 天**；
- 2026-12-11 决定不在系统完成前用脚本预先积累，因此这之前的航班数据会永久缺失（R01 §4）。

## 7. 特殊情况

- D+14 以内的未来日期也能查，但只用于预测，不入库；
- 超出 D-91 的请求返回 400，属于 `REQUEST_REJECTED`，不重试（D02 §6.1）。

## 8. 配置草案

```yaml
dataset:
  id: aahk.flight
  ckan_id: aahk-team1-flight-info
  provider: aahk
  title_en: Flight Information
  data_dictionary_url: https://www.hongkongairport.com/iwov-resources/misc/opendata/Flight_Information_DataSpec_en.pdf
  status: draft

resources:
  - id: aahk.flight.passenger_arrival
    source: aahk
    url_template: https://www.hongkongairport.com/flightinfo-rest/rest/flights/past?date={date}&lang=en&arrival=true&cargo=false
    params:
      date: { type: date, format: yyyy-MM-dd, range: [ "D-91", "D+14" ] }
    format: json
    classification: { shape: record, publication: partitioned, access: param_api, backfill: api_window }
    schedule: { cron: "0 0 6 * * *", tz: Asia/Hong_Kong, partitions: [ "D-3", "D-2", "D-1" ] }
    freshness: { expected_interval: 1d }
    backfill: { window: [ "D-91", "D-1" ] }
    finalize: { after_fetches: 3 }
    hash_scope:
      select: "$[?(@.date == '{date}')]"
      ignore: [ lastUpdatedTime ]
    validators: [ { expect_content: json } ]
    request_rejection:                    # 超出 D-91～D+14 的 400 算参数越界，不重试（D02 §6.1）
      - { status: 400, body_contains: "out of valid range" }
  # passenger_departure / cargo_arrival / cargo_departure 只有 arrival / cargo 参数不同
```

## 9. 待定问题

| 编号 | 问题 | 建议 |
|---|---|---|
| flight-Q1 | 是否只采客运（原 D01-Q2） | 4 种组合都采，体积很小（默认） |
| flight-Q2 | `flight[0]` 是否一定是承运航班 | 编码时用样本核对航空公司代码 |
| flight-Q3 | `status` 的完整取值 | 积累一周数据后统计 |

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 从 R01、D01 v0.5 §3.1 / §7.4 / §10、D02 v0.4 §3.2 / §5.2 / §5.3 / §9.5 迁出 |
| v0.2 | 2026-12-14 | RV01：修正响应分块描述（不固定 3 块）；变化判断补充规范化 JSON |
| v0.3 | 2026-12-14 | RV02 #3.2：配置草案新增 `request_rejection` |
