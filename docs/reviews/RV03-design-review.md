# RV03 评审意见整理：P01 第 3 步实施计划 + 3a 代码

| 项目 | 内容 |
|---|---|
| 文档编号 | RV03 |
| 日期 | 2026-12-14 |
| 评审对象 | P01 v0.2；3a 代码（rawstore、V2__raw.sql） |
| 评审请求 / 原文 | [RV03-request.md](RV03-request.md)、`raw/RV03-agents-output.txt` |
| 处理方式 | 逐条对照 P01、D02 / D03 与代码核实；**不默认评审意见正确** |
| 状态 | ✅ 已处理：P01 → v0.3；3a 代码修 #5.1 |

结论标记：✅ 采纳 · 🔶 采纳问题、改用其他方案 · ⏸ 延后 · ❌ 不采纳

---

## 0. 总体判断

- 评审在本机跑了 `./mvnw verify`：38 个不需要 Docker 的测试通过，13 个集成测试因为没有 Docker 被跳过，与本机 51 个全过一致。
- 3a 代码抽查结论：规则顺序、拆分的严格不等、p′ 字段、`lead()` 区间 SQL、`ensureBlob` 并发行为都正确；**只发现 #5.1 一处缺陷**，已核实并修复。
- 计划层面的意见大多是"P01 没写清楚，按字面实现会出错"，基本都成立。最关键的三条：事务边界（#2.1）、水位线在冲突/隔离时不能更新（#2.3）、任务租约与超时冲突（#2.2）。

---

## 1. 逐条结论

| # | 问题 | 核对 | 结论 | 处理（写进 P01 v0.3） |
|---|---|---|---|---|
| 1.1 | `Slots` 用 `floor(now/every)` 在提前几毫秒唤醒时会落回上一格；cron 若用 `Instant.now()` 作 `scheduled_at`，多实例键不同 | 属实 | 🔶 | 不用 `floor(now)`：触发点安排在 `slot + offset`，`scheduled_at = round((now − offset) / every) × every`（取**最近**网格点，容忍 ±every/2 的抖动）；cron 的 `scheduled_at` 取"距 now 最近的 cron 时刻"（`CronExpression.next(now − 1min)`，在 ±1 分钟内才采用），绝不取 `now`。`every` 必须整除 1 小时，否则 catalog 校验报错（P01 §2.8.1） |
| 1.2 | `runNow` 的键会和网格撞上被吞掉 | 属实 | ✅ | `runNow` 用独立键 `manual:<uuid>`，`deadline_at = null`，不参与网格去重 |
| 1.3 | `stop_after_new_content` 要按 HKT 日期比较；3c 补数不能改写"当天已拿到新内容" | 属实 | ✅ | 按 `schedule.zone()` 取 `LocalDate`；水位线拆出 `last_live_new_content_at`，只由 LIVE 的 NEW_CONTENT 更新 |
| 2.1 | 事务边界没写清，可能把 HTTP 包进事务占住连接 | 属实 | ✅ | 明确 3 段短事务：Tx1 领取 → 事务外限速 + HTTP + 校验 → Tx2 `rawstore`（自带事务）→ Tx3 收尾（任务状态 + `fetch_log` + 水位线 + 源站健康）；`TaskExecutor.execute()` **不加** `@Transactional` |
| 2.2 | 先标 running 再排队限速，5 分钟回收阈值可能误伤；3c 必然超时 | 属实 | ✅ | 改为**租约**：领取时写 `lease_until`（live = now + 10 分钟，archive = now + 30 分钟），执行中每 60 秒续租；回收器只回收 `lease_until < now` 的任务；领取数量 ≤ 空闲执行槽；Tx3 更新带 `where status = 'running' and lease_token = :token`，影响 0 行就放弃 |
| 2.3 | CONFLICT / quarantined 若更新 ETag，下次条件请求会 304 卡死 | 属实，影响大 | ✅ | 水位线更新规则表（P01 §2.8.3）：只有 NEW_CONTENT / UNCHANGED 改 ETag 和 Last-Modified；CONFLICT、quarantined、各类失败一律不改 |
| 3.1 | 异常分类要沿 cause 链；`UnresolvedAddressException` 不是 `IOException`；SSL 失败要区分；其他 4xx 要有兜底 | 属实 | ✅ | 分类表写进 P01 §2.8.4；未预期 4xx → `REQUEST_REJECTED`（不重试）+ warn |
| 3.2 | 探针用 HEAD，405 会被误判一直 down | 属实 | ✅ | 2xx / 3xx / 405 都算源站存活；探针资源优先选固定 URL 的静态文件 |
| 3.3a | 连续失败计数何时清零没写 | 属实 | ✅ | 只有 NEW_CONTENT / UNCHANGED / 探针成功清零；TRANSIENT_ERROR 递增；资源级结果不增不减 |
| 3.3b | catalog 没解析 `validators`，3b 用不了 | **属实**（`ResourceConfig` 确实没有该字段） | ✅ | 3b 范围加一项：`ResourceConfig` 增加 `validators`（`expectContent`、`minRecords`、`minSize`）；snapshot 的 CSV 默认 `minRecords = 1` |
| 3.4 | 进程内限速多实例会翻倍 | 属实 | ✅ | P01 写明 V1 单实例；多实例时按实例数下调或改集中式限速 |
| 4.1 | 测试缺 5 条关键路径 | 属实 | ✅ | 补进 P01 §2.5 |
| 5.1 | `quarantine` 和 `versions` 没截断微秒；`versions(k, t, t)` 会返回覆盖 t 的版本 | **代码核实属实** | ✅ | **已修**：两处入口都截断；`from ≥ to` 直接返回空；新增测试 `emptyIntervalReturnsNothing`（测试总数 51 → 52） |
| 5.2 | 3c 的 `BlobStore` 只有 `byte[]`，会把整包读进内存 | 属实 | ✅ | 3c 为 `BlobStore` 加 `put(key, Path)` 和 `localPath(key)` / `copyTo(key, Path)`，`ZipFile` 直接打开文件 |

## 2. §4 差异的最终结论

| 编号 | 评审结论 | 最终 |
|---|---|---|
| 4.1 不用 ShedLock | 有条件同意 | 采纳，条件按 #1.1、#1.2 写进 P01 |
| 4.2 只有 healthy / down | 同意 | 不变 |
| 4.3 不用 Spring Batch | 同意 | 不变 |
| 4.4 `byte[]` | 有条件同意 | 单文件接口保持 `byte[]`；存档包走文件（#5.2） |

## 3. 评审没提到、我补充的

1. **重启时当前格子**：评审建议"可选地补触发当前槽位"。我采纳为默认行为：启动时若当前网格点的任务不存在，立即插入一条（唯一约束保证不会重复），否则重启后最多要等 10 分钟才有第一次抓取，不方便验证。
2. **租约令牌**：#2.2 只靠 `status = 'running'` 判断不够——被回收后又被另一个执行器领走，状态仍是 running。所以加 `lease_token`（每次领取生成新 UUID），收尾时一并比对。
