# D02 采集层设计

| 项目 | 内容 |
|---|---|
| 文档编号 | D02 |
| 版本 | v0.11 |
| 日期 | 2026-12-15 |
| 上游文档 | D00 总体架构、D01 数据集注册表 |
| 相关档案 | `docs/datasets/`、`docs/reference/sources.md`、D09 §2 |
| 下游文档 | D03 原始层、D06 事件与调度 |
| 状态 | 初稿，待评审；数据集专属内容已于 v0.5 迁出 |

---

## 0. 范围与边界

**采集层（ingest 模块）负责**：按注册表的配置，把外部数据**原样**拿回来，交给原始层，并记录每一次抓取。

| 做 | 不做 |
|---|---|
| 发请求、跟随重定向、限速、重试 | 解析业务字段（处理层的事） |
| 判断内容有没有变化 | 修改或清洗内容 |
| 轻量内容校验（是不是期望的格式） | 判断数值是否合理（处理层校验） |
| 下载存档包，交给原始层（解包登记由 rawstore 做，D03 §6） | 决定 schema 版本（处理层） |
| 记录抓取日志、源站健康 | 写 Staging / Core |

**输入**：catalog 中 `active` 状态的资源配置（D01）。
**输出**：原始字节 + 抓取元信息 → rawstore（D03 §9）；是否是新版本、发不发事件由 rawstore 决定（D03 §4、§7）。

---

> 本文只写通用规则（D00 §0.1）。具体数据集的采集计划、补数量见 `docs/datasets/`；出现的具体数据集只作示例。

## 1. 核心抽象

### 1.1 接口

```java
public interface SourceConnector {
    boolean supports(ResourceConfig resource, FetchMode mode);
    FetchOutcome fetch(FetchRequest request);     // 一次请求 → 一个结果，不重试（重试由执行器统一处理）
}
```

| 类型 | 主要内容 |
|---|---|
| `FetchRequest` | `resourceId`、`mode`（live / archive / refetch）、解析后的最终 URL、参数（如 `date`）、条件请求头（ETag / Last-Modified）、幂等键 |
| `FetchOutcome` | 结果类型（§6）、状态码、响应头、正文（流）、实际 URL、耗时、内容哈希 |
| `FetchMode` | `LIVE` 当前版本；`ARCHIVE` 存档补数；`REFETCH` 窗口内重抓 |

### 1.2 Connector 实现

| Connector | 场景 | 选用条件 |
|---|---|---|
| `HttpFileConnector` | 固定 URL（包括查询参数固定的动态接口） | `access: static_file` |
| `ParamApiConnector` | URL 模板 + 参数展开 | `access: param_api` |
| `ArchiveConnector` | data.gov.hk 历史存档 API | `backfill: archive` 的补数和每日补齐（§4、§9） |
| `CkanMetaConnector` | CKAN 元数据 | 所有数据集的元数据同步（D01 §4.2） |
| `PushReceiver` | 上游推送（后期） | — |

`HttpFileConnector` 和 `ParamApiConnector` 共用同一个 HTTP 客户端和同一套源站策略（§8），区别只在 URL 怎么生成。

---

## 2. 采集任务模型

### 2.1 任务

每一次要抓的东西都是一个 **FetchTask**：

| 字段 | 说明 |
|---|---|
| `task_id` | 主键 |
| `resource_id` | 资源 |
| `variant` | 语言变体；没有变体为 `default`（D01 §2.3） |
| `mode` | live / archive / refetch |
| `partition_key` | 分区参数，例如航班的 `date=2026-12-10`，存档包的时间戳 `20230701`；静态文件为空 |
| `idempotency_key` | 定时任务：`resource_id + variant + mode + partition_key + scheduled_at`，有唯一约束，同一键只插入一次（多实例去重靠它，§10）；手动任务 `manual:<uuid>`、恢复任务 `recover:<uuid>`，不参与去重 |
| `scheduled_at` | 计划时刻，**只由配置和时间决定、与实例无关**：`every` 对齐到网格 `floor(now / every) × every`（`every` 必须整除 1 小时）；cron 取触发时刻本身（§10） |
| `deadline_at` | 重试截止时间，**生成任务时算好**：固定间隔 = `scheduled_at + every`；cron = `CronExpression.next(scheduled_at)`；补数作业、首次分区回溯为空（§6.2） |
| `status` | `pending → running`；可重试的失败回到 `failed`（等待重试）；**挂起态** `blocked`（带 `blocked_scope`，恢复后回 `pending` 或 `superseded`，§6.5）；终态：`succeeded / unchanged / conflict / skipped / superseded / quarantined / dead`（对照见 §6.4） |
| `blocked_scope` | `SOURCE`（源站暂停）/ `RESOURCE`（资源暂停）；只在 `blocked` 时有值 |
| `attempts` / `next_attempt_at` | 重试控制 |
| `lease_until` / `lease_token` | 执行租约：领取时写入（live 10 分钟），执行中每 60 秒续租；租约过期的 `running` 任务被回收为 `failed`。收尾时按 `lease_token` 比对，被回收过的执行只记日志、不改状态 |
| `job_id` | 预留，V1 为空。存档补数**不走** `ops.fetch_task`：补数的单位是"包"，状态、断点、计数都在 `raw.bundle`（D03 §5.3），结果由 `BackfillReport` 返回并写日志 |

### 2.2 水位线

每个资源（以及每个分区）维护一条水位线，表示"已经可靠拿到哪里"：

| 资源类型 | 水位线含义 |
|---|---|
| `overwrite` | 最后一个新内容的抓取时间 + 内容哈希 |
| `cumulative` | 最新内容哈希 + 文件内的最大日期 / 月份 |
| `rolling` | 最新内容哈希 + 文件内的最大观测时间（窗口每滑动一次都是新版本，属正常） |
| `partitioned` | 每个分区的最新哈希 + 已抓次数 + 是否已定稿（§5.3） |
| 存档补数 | 已完成的最早 / 最晚周期 |

水位线写在 `ops.ingest_watermark`，和抓取日志在同一事务内更新。更新规则：

| 结果 | ETag / Last-Modified | 内容哈希 | 最后新内容时间 | 最后 live 新内容时间 | 最后成功时间 |
|---|---|---|---|---|---|
| NEW_CONTENT（live） | 更新 | 更新 | 更新 | 更新 | 更新 |
| NEW_CONTENT（refetch / 存档） | 不改 | 不改 | 更新 | 不改 | 不改 |
| UNCHANGED（200 看到 / 向前延伸，或 304） | 有新值才更新 | 不改 | 不改 | 不改 | 更新 |
| CONFLICT、quarantined、所有失败 | **不改** | **不改** | 不改 | 不改 | 不改 |

- 冲突和隔离的内容即使带了 ETag 也不能写进水位线，否则下次条件请求会拿到 304，一直卡在错误状态（RV03 #2.3）；
- `stop_after_new_content: daily` 只看"最后 live 新内容时间"，按资源时区的日期判断，存档补数不会让当天的 live 抓取提前停止（RV03 #1.3）。

水位线里的哈希只是缓存，**版本是否为新以原始层的版本时间线为准**（D03 §4）。

---

## 3. 内容变化判断

每次请求的结果都要留记录；**是不是新版本由原始层判断**（D03 §4）：

```
请求 ─┬─ 304 Not Modified → 记 "unchanged (304)"，不下载正文；调用 rawstore.recordSighting
      └─ 200              → 采集层算 change_hash（§3.2），连同正文交给 rawstore.land()，按时间线判断（D03 §4.2）：
                              ├─ 与前一版本相同 → UNCHANGED（看到：更新 last_seen_at，正文丢弃）
                              ├─ 与后一版本相同 → UNCHANGED（向前延伸，存档补数时常见）
                              ├─ 同一时刻已有不同内容 → CONFLICT（D03 §4.2 规则 0，告警）
                              └─ 其他           → NEW_CONTENT（存储，rawstore 发 RawFileLanded）
```

"内容没变"的记录不能省：它证明数据在这个时刻仍然有效（D00 §5.2）。

### 3.1 条件请求

采集层记住每个资源上一次响应的 `ETag` 和 `Last-Modified`，下一次请求自动带上对应的条件头，**不需要按源站配置**：

| 上次响应带了 | 下次请求带 |
|---|---|
| `ETag` | `If-None-Match`（同时有 Last-Modified 就一起带 `If-Modified-Since`） |
| 只有 `Last-Modified` | `If-Modified-Since` |
| 都没有 | 不带，每次全量下载，只靠哈希 |

条件请求只是省带宽的优化，**最终以内容哈希为准**：源站的 Last-Modified 可能变了而内容没变，也可能反过来。各源站的实测能力记在 `docs/reference/sources.md`，只供参考。

### 3.2 哈希的范围

- 默认对**完整响应正文**取 SHA-256；
- 响应里含有**不属于本次请求的内容**（例如相邻分区的数据），或者**每次请求都会变的字段**（例如服务端生成时间），全文哈希就永远不会稳定。这类资源配置 `hash_scope`（D01 §7.2）：
  ```yaml
  hash_scope:
    select: <JSONPath>        # 只取属于本资源 / 本分区的部分，可引用参数，如 {date}
    ignore: [ <field>, ... ]  # 计算前删掉的易变字段
  ```
- `hash_scope` 只影响"判断有没有变化"，**存储的仍是完整的原始正文**；
- **`change_hash` 由采集层计算**，交给原始层（D03 §3）；存档包成员由采集层提供的 `ContentInspector` 按同一规则计算（D03 §6.1），原始层不解析内容；
- 计算方法：`select` 的结果（JSONPath 返回数组）先**规范化**——递归删除 `ignore` 中的字段、对象键排序、紧凑序列化（UTF-8、无多余空白）——再取 SHA-256；没配 `hash_scope` 时 `change_hash = sha256`；
- 没配 `hash_scope` 的资源如果"未变化比例"长期为 0，告警提示检查（§12）。

> 示例：`aahk.flight` 的响应带前后两天和 `lastUpdatedTime`，见其档案 §4。

---

## 4. 实时与存档的协同

```
           ┌── 今天 ──────────────── LIVE 轮询：保证时效
时间轴 ────┤
           └── ≤ 昨天 ───────────── ARCHIVE 补数：保证完整（只限 backfill=archive 的资源）

每晚 02:00 HKT 之后（当时应用没在运行，则启动后第一次 tick 补跑）：每日补齐任务；锁名 nightly-archive:<日期>，一天只跑一次
  对每个 backfill=archive 的资源：
    1. 按天查询 list-file-versions（昨天），取 timestamps-zip
    2. 下载昨天的日包
    3. 原始层解包并按时间线规则落地（D03 §4.2）：live 已拿到的内容只把版本起点前移（向前延伸），只有 live 漏掉的内容产生新版本
```

- **不做逐版本对账的原因**：版本列表只有时间戳、没有哈希，live 的抓取时间和存档的版本时间也对不上，两边没法逐条比较。直接下载日包再按哈希去重，效果相同，逻辑更简单；
- 存档最新只到昨天，时间按 GMT+8（data.gov.hk API 规范）；
- 只适用于 `backfill: archive` 的资源；`self_contained` 不需要（最新一份即全部历史），`api_window` 用分区重抓（§5.3），`none` 无法补。

---

## 5. 按发布方式的采集策略

### 5.1 总表

| 发布方式 | 轮询 | 变化判断 | 补数 |
|---|---|---|---|
| overwrite 覆盖式 | 与更新周期相同；`backfill: none` 时**不得长于**更新周期 | 条件请求 + 哈希 | 存档（有的话） |
| cumulative 累积全量 | 在发布时间之后安排一段重试窗口 | 条件请求 + 哈希 | 不需要：最新一份就包含全部历史 |
| partitioned 按时间分区 | 每天，覆盖一个重抓窗口（§5.3） | 每个分区分别哈希 | 按分区回溯，受 API 窗口限制 |
| rolling 滚动窗口 | 短于窗口长度 | 哈希；窗口每次滑动都是新版本，重叠记录由处理层去重 | 存档 |

> v0.8 起没有 `on_change`：更新时间不规律只影响轮询间隔，用 `schedule` 表达（RV01 #1.3）。

### 5.2 采集计划的确定原则

具体计划写在数据集档案和 YAML 里，**并写明理由**。确定时按以下原则：

1. **overwrite**：间隔等于数据更新周期。有存档的可以放宽（每晚补齐会补上，只影响实时性）；没有存档的不能放宽（错过的版本永久丢失）。
2. **cumulative**：从 Last-Modified 或存档版本时间推断发布时间，在其后安排几次重试；拿到 `NEW_CONTENT` 后当天停止（`schedule.stop_after_new_content: daily`）。
3. **partitioned**：见 §5.3。
4. **更新很慢的数据**（月度、年度）也每天检查一次，前提是单次下载成本低；内容不变只记"又看到一次"。
5. **同一源站的多个资源错开**时间，避免整点并发挤占限速。

> 示例：各数据集的计划及理由见 `docs/datasets/` 各档案 §4。

### 5.3 partitioned 资源的分区重抓与定稿

适用于 `publication: partitioned`：同一资源按**时间参数**（日期）拆成多个分区，每个分区单独抓取、单独判断变化，一段时间后定稿（D01 §3）。

1. **重抓窗口**：`schedule.partitions` 给出每次要抓的相对分区（如 `D-3 … D-1`），因为近期分区的内容可能还在变；
2. **定稿**：每个分区抓满 `finalize.after_fetches` 次后定稿，之后不再抓；中间内容没变的那几次记 `UNCHANGED`；
3. **首次启用**：为 `backfill.window` 内的所有分区一次性生成任务，按源站限速执行；窗口以外的历史拿不到，在 coverage 中如实记录；
4. **相邻分区的数据**：响应里可能带相邻分区，采集层**原样保存**，用 `hash_scope` 只对本分区判断变化，处理层只取本分区（D04）；
5. **窗口以外的请求**被源站拒绝（4xx）属于 `REQUEST_REJECTED`，不重试。

> 示例：`aahk.flight`（D-3…D-1、抓 3 次定稿、首次补 364 个请求），见其档案 §4。

---

## 6. 结果分类与重试

### 6.1 结果类型

每次请求都归入下面一类，**分类决定后续动作**：

| 结果 | 典型情况 | 动作 |
|---|---|---|
| `NEW_CONTENT` | 200，原始层判定为新版本（D03 §4） | 存储，原始层发事件 |
| `UNCHANGED` | 304，或原始层判定为"看到"或"向前延伸"（D03 §4.2） | 记日志 |
| `CONFLICT` | 原始层判定为同刻冲突（D03 §4.2 规则 0） | 正文已保存为冲突记录，原始层告警；不重试 |
| `TRANSIENT_ERROR` | 超时、连接重置、5xx、408、429；存档 `get-file` 对版本列表里出现过的时间戳返回 404 | 退避重试（§6.2） |
| `REQUEST_REJECTED` | `param_api` 资源的已知参数报错：响应命中资源配置的 `request_rejection`（例如 `status: 400` 且正文含 `out of valid range`） | **不重试**，标 `skipped`，记原因 |
| `RESOURCE_GONE` | `static_file` 资源返回 404 / 410；`param_api` 资源返回**未命中** `request_rejection` 的 404 / 410 | **暂停该资源**，立即告警，触发一次 CKAN 元数据同步（D01 §4.2）；URL 失效不能等新鲜度告警才发现 |
| `CONTENT_MISMATCH` | 200 但内容不对：期望 CSV 拿到 HTML，或数据条数少于 `min_records`（§7） | 正文进隔离区，告警，不重试 |
| `ACCESS_DENIED` | 401 / 403 | **只暂停该资源**，告警，等人工处理（可能只是某个资源被拒，不影响同源站的其他资源） |
| `CONFIG_ERROR` | TLS 证书校验失败、DNS 解析不了 | **整个源站暂停**，告警，等人工处理 |

> 存档 `list-file-versions` 某天没有版本时返回 **200 + 空列表**（样本已确认），这是正常的"无数据"，记 `UNCHANGED`；`get-file` 只对列表里出现过的时间戳调用，所以此时的 404 视为接口异常（RV01 #2.1）。`list-file-versions` 本身返回 404 / 410 同样视为接口异常：按 `TRANSIENT_ERROR` 有限重试，用尽后告警并暂停该补数作业（RV02 #3.2）。

### 6.2 重试策略

- 只有 `TRANSIENT_ERROR` 会重试；
- 指数退避加随机抖动：`min(30s × 2^n, 30min)`，最多 6 次；
- 遇到 429 时优先按 `Retry-After` 等待；
- **重试截止**：按任务的 `deadline_at`（§2.1，生成任务时已算好，不按失败时刻推算）。计算退避时若 `next_attempt_at ≥ deadline_at`，**当场**标 `superseded`，由下一轮接手（避免 10 分钟一轮的资源叠出多轮并发重试）。例：每天 09:30～12:30 每小时一次的 cron，09:30 任务的截止是 10:30，12:30 任务的截止是次日 09:30。`deadline_at` 为空（补数作业、首次分区回溯）不受此限；
- **执行前检查**：每次执行（含重试）前先检查停止条件，例如 `stop_after_new_content` 当天已满足 → 标 `skipped`；
- 重试用尽 → `dead`，进入失败任务列表，可以人工重放。

### 6.3 源站熔断

**只有 `TRANSIENT_ERROR` 和 `CONFIG_ERROR` 计入源站健康**。`REQUEST_REJECTED`、`RESOURCE_GONE`、`ACCESS_DENIED`、`CONTENT_MISMATCH` 都是单个资源的问题，计入只会误伤同源站的其他资源。

| 条件 | 状态 | 行为 |
|---|---|---|
| 正常 | `healthy` | — |
| 最近 10 分钟**至少 5 次**计入的请求，且失败率 > 50% | `degraded` | 降低并发，延长间隔 |
| 出现 `CONFIG_ERROR`，或连续 10 次计入的失败 | `down` | 该源站的任务标 `blocked(SOURCE)`，调度器停止生成新任务；每 15 分钟发一次**专用探针** |

- 最小样本数是为低频源站设的：一天只请求几次的源站，一次失败就是 100%；
- `degraded` 是滑动窗口的**实时计算结果**：每次计入请求时、以及每分钟定时重算一次，窗口内不再满足条件就回到 `healthy`（RV02 #3.4）。低频源站因此进不了 `degraded`，这是可接受的：它们靠"连续 10 次失败 → `down`"兜底；
- 探针 = TLS 握手 + 对一个已知资源发 `HEAD`，**不用业务任务**，所以不消耗任务的重试次数；探针成功 → `healthy`，按 §6.5 恢复 `blocked(SOURCE)` 的任务。

> 依据：样本抓取时 Zscaler 导致 6 个源站中 5 个整体失败（R01 前置问题）。按源站熔断，能把"一个源站的问题"和"一堆独立的失败"区分开。

### 6.4 结果与任务状态对照

| 结果 | 任务状态 |
|---|---|
| `NEW_CONTENT` | `succeeded` |
| `UNCHANGED` | `unchanged` |
| `CONFLICT` | `conflict` |
| `TRANSIENT_ERROR` | 可重试 → `failed`（等待重试）；用尽 → `dead`；到截止时间 → `superseded` |
| `REQUEST_REJECTED` | `skipped` |
| `RESOURCE_GONE`、`ACCESS_DENIED` | `blocked(RESOURCE)` |
| `CONTENT_MISMATCH` | `quarantined` |
| `CONFIG_ERROR` | `blocked(SOURCE)` |
| 执行前检查发现停止条件已满足 | `skipped` |

### 6.5 挂起与恢复

- **挂起期间调度器不为该资源（`RESOURCE`）或该源站下所有资源（`SOURCE`）生成新任务**，避免停机期间积压；
- **恢复触发**：
  - `SOURCE`：探针成功（§6.3），只放行 `blocked_scope = SOURCE` 的任务，资源级暂停不受影响；
  - `RESOURCE`：① 发现该资源的关键配置（`url`、`url_template`、`params`、`source`）哈希变了，自动解除；② `IngestFacade.resume(resourceId)` 手动解除。暂停记录在 `ops.resource_pause`（含暂停时的配置哈希），调度器每次生成任务时比对；
- **恢复时怎么补**：已过 `deadline_at` 的挂起任务一律 `superseded`，再按资源类型补一轮：

| 资源 | 补什么 |
|---|---|
| `overwrite` / `rolling` / `cumulative` | 立即生成 1 个任务 |
| `partitioned` | 为所有**未定稿**且仍在 API 窗口内的分区各生成 1 个任务（停机超过重抓窗口时，靠这一步补回定稿次数） |
| 补数作业 | 从断点续跑 |

- 任务**不固化 URL**：执行时按当前配置重新生成，所以改过 URL 的资源恢复后直接用新 URL（RV02 #3.1、#3.2）。

---

## 7. 轻量内容校验

采集层只检查"拿到的是不是期望的那种东西"，不检查业务内容：

| 校验 | 说明 | 依据 |
|---|---|---|
| `expect_content` | 按内容开头嗅探类型：HTML（`<!DOCTYPE`、`<html`）、JSON（`{` / `[`）、ZIP（`PK`）、CSV（文本 + 分隔符） | 统计处 CSV 链接返回 200 + HTML 网页 |
| `min_size` | 正文不能为空或太小 | — |
| `min_records` | 至少有几条数据。CSV：表头之后的**非空行**数（去掉 BOM、空白行）；JSON：配 `records_path`（如 `$.dataSet`）时数该数组的元素，没配只检查非空。**`shape: snapshot` 的 CSV 默认 1** | 早期存档里有只含表头的 68 字节空 CSV（RV01 #4.3、RV02 #4.3） |
| `json_path` 断言 | 例如统计处 `$.header.status.code == 0` | 统计处 JSON 自带状态 |
| 记录 BOM | 只记录有没有 BOM，**不去掉** | en / tc 文件 BOM 不一致 |

校验不过 → `CONTENT_MISMATCH`。存档包成员不走隔离区，由 `ContentInspector` 判为无效（D03 §6.1）。

---

## 8. 网络与 TLS

### 8.1 规则

1. **禁止在代码里关闭证书校验**，也不提供这种配置项；
2. 信任库可配置：JDK 默认信任库 + 部署环境挂载的额外 CA（按 `tls_profile` 选择）；
3. 代理可配置（`HTTPS_PROXY` / `NO_PROXY`）；
4. 每个源站独立限速和并发（D01 §7.1）；
5. 请求头带项目标识的 User-Agent；
6. 超时：连接 10 秒、读取 60 秒，存档大包读取 300 秒；
7. 客户端直接用 JDK `HttpClient`（HTTP/1.1，跟随重定向，系统代理），**不包 Spring `RestClient`**：结果分类要看原始异常类型（`HttpTimeoutException`、`SSLException` 的 cause 链等），`RestClient` 会再包一层；304 和非 2xx 也要逐个处理，不需要它的转换器。

异常和状态码的分类：

| 输入（沿 cause 链查找） | 结果 |
|---|---|
| `HttpTimeoutException`、`ConnectException`、`SocketException`、`EOFException`、`ClosedChannelException` | TRANSIENT_ERROR |
| `SSLException` 且 cause 链含 `SocketException` / `EOFException`（握手时断线） | TRANSIENT_ERROR |
| 其他 `SSLException`（证书、主机名） | CONFIG_ERROR |
| `UnresolvedAddressException`（不是 `IOException` 子类）、`UnknownHostException` | CONFIG_ERROR |
| 未预期的其他异常 | TRANSIENT_ERROR + error 日志（有限重试后 dead） |
| 401 / 403 → ACCESS_DENIED；static_file 的 404 / 410 → RESOURCE_GONE；408 / 429 / 5xx → TRANSIENT_ERROR；其他 4xx → REQUEST_REJECTED（不重试） | — |

### 8.2 运行环境里的 HTTPS 代理

部署环境可能有 HTTPS 中间人代理（例如公司网络的 Zscaler），表现为部分源站 `CONFIG_ERROR`，证书签发者不是公共 CA。采集层的应对只有两条：

1. 按 §8.1 通过 `tls_profile` 挂载额外的 CA；
2. 启动时对每个源站做一次 TLS 握手自检，失败的源站直接标 `down`，日志里打印证书签发者，方便判断是不是代理问题。

各环境怎么安装证书，见 D09 §2。

---

## 9. 存档补数细节

### 9.1 接口用法

| 步骤 | 接口 | 注意 |
|---|---|---|
| 1. 查版本 | `list-file-versions?url=&start=&end=` | 单次最多返回 1 万条；**按天查询**（2023 年气温一天约 720 个版本，一个月约 2.2 万个，按月查会超限）；补数只用返回里的 `timestamps-zip` 定位要下载的包 |
| 2. 下载 | `get-file?url=&time=` | 返回 302，跟随即可；`time` 用版本时间戳或包的时间戳；只对版本列表里出现过的时间戳调用 |
| 3. 解包 | — | 见 §9.2 |

> 落在月包时期的日期，按天查询返回的都是同一个月包（时间戳为当月 1 日，R01）。按包的时间戳去重，一个月只下载一次。

**URL 变更**：资源配了 `url_history` 时，按各 URL 的有效期把补数范围分段，每段用当时的 URL 调存档 API（RV01 #4.6）。

### 9.2 存档包的格式（样本实测）

| 特征 | 说明 |
|---|---|
| 两种包 | 近期是**日包**（`period: D`）；较早的是**月包**（`period: M`，时间戳为当月 1 日） |
| 包内路径 | `URL编码的原始目录/YYYYMMDD-HHmm-原文件名` |
| 额外文件 | 每个包里夹着数据字典 PDF（内容只是一个链接）；文件名有 `YYYYMMDD-0000-data-dictionary.pdf` 和早期的 `YYYY-MM-DD-data-dictionary.pdf` 两种 |
| 目录条目 | 早期月包里有一个目录条目 |
| 条目顺序 | 包内条目**不按时间排序** |
| 空文件 | 早期月包里有只含表头的 CSV |
| 重复内容 | 包内大量重复（示例：`hko.regional_weather` 2023-07 气温月包 22,341 个文件，只有 4,454 个不同内容） |

### 9.3 处理流程

采集层只负责下载：拿到整包后调用 `rawstore.landBundle()`。整包保存、解包、成员分类、去重、版本登记和事件都由原始层完成，见 D03 §6。包落地后发**一个** `RawBundleLanded` 事件（不按成员逐个发，D03 §6.3）。

### 9.4 补数作业

- **不用 Spring Batch**：按天循环 + `raw.bundle` 断点，入口 `IngestFacade.backfill(resource_id, from, to)`，同步执行；一次最多 366 天，`to` 必须早于今天（HKT）；
- 一个处理单位 = 一个存档包（一天或一个月）；月包在当月每天的版本列表里都会出现，按 `(period, timestamp)` 去重，只下载一次；
- 支持断点续跑：已经完成的包跳过（`hasCompleteBundle`），中途失败的包由原始层从 `last_committed_seq` 续跑；单天或单包失败记入报告，其余照常完成；
- 补数和日常采集用**不同的并发配额**：补数在单独的虚拟线程上跑，不占 live 的执行槽；限速按 `datagovhk_archive` 源站；
- 存档成员的判断（`ContentInspector`）：`change_hash` = sha256（`hash_scope` 以后再做），按 `validators` 判无效（如只有表头的空 CSV）。

### 9.5 补数量估算

每个 `backfill: archive` 的数据集在档案里给出补数范围和体积估算。首次补数**先补较短的范围**（如最近 1 年），用实际体积修正估算后再补全。

---

## 10. 调度

| 场景 | 机制 |
|---|---|
| 日常采集 | **单一调度循环**（默认每 5 秒一次 tick），每次 tick 依次：回收过期租约 → 续租 → 源站探针 → 生成任务 → 派发。生成任务时为每个 active 资源插入"当前格子"的任务：`every` 取 `floor(now / every) × every`，cron 取 `(now − 2 分钟, now]` 内的触发时刻；已存在就被 `idempotency_key` 唯一约束跳过 |
| 任务执行 | 执行器从 `ops.fetch_task` 领取到期任务（`FOR UPDATE SKIP LOCKED`，每次领取数 ≤ 空闲执行槽），在虚拟线程上执行，按源站配额限速 |
| 存档每日补齐 | 每晚 02:00 HKT 之后（§4），由调度循环检查是否到点，在后台执行；多实例用 `ops.shedlock` 表加锁 |
| 补数 | 手动或接口触发（§9.4） |
| 元数据同步 | 每天一次（D01 §4.2） |

- **为什么不用 ShedLock**：计划时刻只由配置和时间决定，与实例无关，多实例同时 tick 也只插入一条；唯一约束对重放天然幂等。每晚补齐和维护任务需要锁，但**不引入 ShedLock 库**：在 `ops.shedlock` 表上用一条 `insert … on conflict … where lock_until <= now` 实现，表结构与 ShedLock 兼容，以后可直接换成库；
- **为什么不给每个资源注册定时器**：catalog 变化时不用取消重注册；某次提前几毫秒唤醒只会重复插入上一格（被唯一约束跳过），下一次 tick 就补上本格，不会漏格；
- 启动后第一次 tick 立即执行，当前格子马上就有任务；停机期间的格子**不补**（§6.5 不积压），有存档的资源由每晚补齐覆盖；
- 源站 down、资源暂停时不生成新任务；
- 一次执行分三段短事务：领取 → （事务外）限速 + HTTP + 校验 → 原始层落地（rawstore 自带事务）→ 收尾（任务状态 + 抓取日志 + 水位线 + 源站健康）。HTTP 和限速等待期间不占数据库连接；
- 限速是进程内的：**V1 单实例运行**；多实例部署时按实例数下调 `rate_limit`，或改集中式限速。

调度和执行分开，好处是：任务可见、可重放；以后拆服务时，执行器可以单独扩容。

---

## 11. 输出约定

### 11.1 交给原始层的内容

| 字段 | 说明 |
|---|---|
| `resource_id`、`variant`、`mode`、`partition_key` | 来源 |
| `request_url`、`final_url` | 请求的 URL 和跟随重定向后的 URL |
| `status`、响应头（Content-Type、ETag、Last-Modified、Content-Length） | 原样 |
| `sha256`、`size` | 内容标识 |
| `change_hash` | 采集层按 `hash_scope` 计算（§3.2）；没配时等于 `sha256` |
| `fetched_at` | 抓取时间（UTC 存储，展示用 HKT） |
| `archived_at` | 存档版本时间（仅 archive 模式） |
| `bom`、`sniffed_type` | 轻量校验结果 |
| `bundle` | 存档模式：包的 `period`、时间戳、`expectedFilenames`（当前 URL 和 `url_history` 的文件名）；整包通过 `landBundle` 交付（D03 §9） |

### 11.2 事件

事件由原始层发出（D03 §7）：live / refetch 产生新版本发 `RawFileLanded`，存档包落地发 `RawBundleLanded`。事件只放指针，不放内容（D00 §5.1 claim-check）。

### 11.3 抓取日志

`ops.fetch_log` 记录**每一次**请求，包括 304、哈希相同、失败。这是计算新鲜度、成功率和"又看到一次"的依据。

---

## 12. 可观测性

| 指标 | 维度 | 用途 |
|---|---|---|
| 请求数 / 结果分布 | 源站、资源、结果类型 | 成功率 |
| 延迟 | 源站 | 发现源站变慢 |
| **新鲜度** = 现在 − 最后一次 NEW_CONTENT | 资源 | 发现源站停更、URL 失效 |
| 未变化比例 | 资源 | 检查轮询频率是否合理 |
| 下载字节数 | 源站、模式 | 成本 |
| 源站状态 | 源站 | healthy / degraded / down |

**告警**：
- 源站 `down`；
- 资源新鲜度超过 `freshness.expected_interval` 的 3 倍；
- 出现 `CONTENT_MISMATCH` 或 `RESOURCE_GONE`；
- 未配 `hash_scope` 的资源"未变化比例"连续一周为 0（§3.2）。

---

## 13. 模块内部结构（草案）

```
ingest/
├── api/            IngestFacade（触发补数、查询任务状态）、事件类型
└── internal/
    ├── schedule/   根据 catalog 生成 FetchTask
    ├── executor/   领取任务、限速、重试（含截止与执行前检查）、熔断与探针
    ├── connector/  HttpFile / ParamApi / Archive / CkanMeta
    ├── http/       HTTP 客户端、TLS profile、代理
    ├── detect/     条件请求、change_hash（hash_scope + 规范化 JSON）、ContentInspector
    ├── validate/   内容嗅探、json_path 断言、min_records
    ├── archive/    存档 API 客户端（查版本、下载包）
    └── backfill/   按天补数、每晚补齐
```

---

## 14. 待定

| 编号 | 问题 | 建议 |
|---|---|---|
| D02-Q4 | HTTP 客户端选型 | ✅ 已定：JDK HttpClient（v0.10 起不再包 `RestClient`，§8.1） |
| — | 上游推送、MQ | 后期，不在 V1 |

> 原 D02-Q1（航班定稿）迁到 `aahk.flight`，D02-Q2 / Q3（天气轮询、补数范围）迁到 `hko.regional_weather`，均已定。

---

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 初稿 |
| v0.2 | 2026-12-11 | 自查修正：①§4 存档"逐版本对账"改为"每晚下载日包 + 哈希去重补齐"（版本列表没有哈希，无法对账）；②§3.2 / §5.3 航班新增 `hash_scope`，只对请求日期那一块计算哈希；③§9.1 存档版本改为按天查询（按月会超过 1 万条上限）；④§10 定时任务改为按 catalog 动态注册；⑤§6.1 401/403 拆为 `ACCESS_DENIED`，只暂停资源；⑥航班定稿简化为固定抓 3 次；⑦天气补数先补 1 年 |
| v0.3 | 2026-12-11 | §5.2 天气轮询由 5 分钟改为 10 分钟；D02-Q2 定稿 |
| v0.4 | 2026-12-11 | 文首加注：数据集专属章节待迁移（D00 §0.2），内容未改 |
| v0.5 | 2026-12-11 | 迁出数据集专属内容（D00 §0.2）：§1.2 / §2.2 改为按分类描述；§3.1 条件请求改为自动；§3.2、§5.3 改为通用规则；§5.2 改为确定原则；§8.2 环境细节移到 D09；§9.5 估算移到档案；§12 告警改用 `freshness.expected_interval`；§14 迁出 Q1～Q3 |
| v0.6 | 2026-12-11 | 配合 D03：新版本判断、存档包解包登记改由原始层负责；§3、§6.1、§9.3、§11、§13 同步 |
| v0.7 | 2026-12-11 | D02-Q4 定稿 |
| v0.8 | 2026-12-14 | RV01：§1.2 / §2.1 / §2.2 / §3 同步（`change_hash` 由采集层计算、规范化 JSON、向前延伸）；§5 去掉 `on_change`、`partitioned` 限定为按时间分区；§6 新增 `RESOURCE_GONE`、408 归瞬时错误、存档空列表与 404 规则、重试截止与执行前检查、熔断只计瞬时 / 配置错误并加最小样本数和专用探针、新增 §6.4 状态对照；§7 新增 `min_records`；§9 补 URL 变更分段和存档包格式；§11 同步 |
| v0.9 | 2026-12-14 | RV02：§2.1 任务补 `variant`、`scheduled_at`、`deadline_at`、`blocked_scope`，`blocked` 改为挂起态；§3 / §6 新增 `CONFLICT`；§6.1 `REQUEST_REJECTED` 改按 `request_rejection` 匹配，`list-file-versions` 404 归接口异常；§6.2 截止按 `deadline_at`；§6.3 `degraded` 实时计算、自动退出；新增 §6.5 挂起与恢复；§7 `min_records` 统计口径；§11.1 补 `variant`、`expectedFilenames` |
| v0.10 | 2026-12-14 | 回写 3b 实施（P01 §4.1、4.5～4.7）：§2.1 幂等键分定时 / 手动 / 恢复，计划时刻对齐网格，新增租约字段；§2.2 水位线更新规则；§6.5 资源暂停记录在 `ops.resource_pause`；§8.1 改用 JDK HttpClient 并加异常分类表；§10 改为单一调度循环、不用 ShedLock、三段事务、V1 单实例；D02-Q4 同步 |
| v0.11 | 2026-12-15 | 回写 3c 实施（P01 §4.3、4.8、4.9）：§2.1 补数不走任务表；§4 每晚补齐启动后补跑、按日期加锁；§9.4 不用 Spring Batch，改为按天循环 + `raw.bundle` 断点；§10 每晚补齐用 `ops.shedlock` 表锁、不引入 ShedLock 库；§13 同步；修订记录顺序更正 |
