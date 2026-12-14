# RV02 复审意见整理（RV01 修改后）

| 项目 | 内容 |
|---|---|
| 文档编号 | RV02 |
| 日期 | 2026-12-14 |
| 评审对象 | D03 v0.3、D02 v0.8、D01 v0.7、D00 v0.10、docs/datasets/ 4 份档案 v0.2 |
| 评审请求 | [RV02-request.md](RV02-request.md) |
| 评审原文 | `raw/RV02-agents-output.txt` |
| 处理方式 | 逐条核对原文；反例逐步手推复现；**不默认评审意见正确** |
| 状态 | ✅ 已处理（2026-12-14）：D00 v0.11、D01 v0.8、D02 v0.9、D03 v0.4、control_points.md v0.2、immd.daily_passenger v0.3、aahk.flight v0.3 |

结论标记：✅ 采纳 · 🔶 采纳问题、改用其他方案 · ⏸ 延后 · ❌ 不采纳

---

## 0. 总体判断

- RV01 落实情况：评审列出 27 条，25 条已落实，2 条落实有误（#1.5b D02 漏改、#5.3 漏改两处）。**我逐处核对，两处遗漏都属实**。
- 指出的文档原文问题 **全部属实**（`blocked` 被写成终态、`RawBundleLanded` 缺 `variant`、`raw.sighting` 以 `file_id` 为键、`ref_alias` 和 `control_points.md` 仍用 `source` 等）。
- 最重要的发现：**D03 §4 的不变式在"同一时刻、不同内容"时会被破坏**（#1.1、#1.2）。两个反例我都手推复现了。评审分别给了两个补丁；我认为两者是**同一个根因**，用一条规则统一修，见 §1.1。
- 评审没有构造出"严格不同时刻"下破坏不变式的反例；我补充证明了修正后的规则在这种情况下成立（§1.1）。

---

## 1. D03 §4 版本时间线

### 1.1 同一时刻、不同内容会破坏不变式（评审 #1.1、#1.2）

**核对**：两个反例都成立。
- #1.1：`v0(10:08,B) → v1(10:09,A) → v2(10:19,B)` 之后，再落 `(10:09, B)`：规则 3 把 v2 的起点改成 10:09，和 v1 同刻；按 `file_id` 排序后 v2 排到 v1 前面，出现相邻两个 B。
- #1.2：p 在 10:29 被看到（`last_seen_at = 10:29`），又在 10:29 落进不同内容 → 走规则 4 新建版本，两个区间在 10:29 相接；之后拆分 p 时，p′ 的起点 = 10:29，按 `file_id` 排到 v2 后面，紧挨着同内容的版本。

**根因**：两个反例都是"**同一时刻 t 观察到两种不同内容**"。这在现实中是一种冲突观测（例如 live 的抓取时间恰好落在整分钟，和存档的分钟级时间戳重合），本来就无法判断谁先谁后；用 UUIDv7 `file_id`（写入顺序）排序等于随机决定因果顺序。

**评审的方案**：对 `t == p.first_seen_at`、`t == p.last_seen_at` 分别打补丁，并加部分唯一索引。
**我的方案**（🔶，一条规则覆盖两种情况）：

1. 新增**规则 0：同刻冲突**。若 K 上有版本 p 满足 `t == p.first_seen_at` 或 `t == p.last_seen_at`（或 `raw.sighting` 里 t 时刻有确认记录），且 `h != p.change_hash`：
   - **不进入时间线**，保留已有版本；
   - 新内容照常存 Blob，登记为 `raw.file(conflict = true)`（不参与排序），发 `RawFileQuarantined(stage=timeline, reason=SAME_INSTANT_CONFLICT)` 告警；
   - 理由：两份内容的时间分辨不出先后，任意选一个都可能错；保留先到的、把后到的留证据，比静默排错序可靠。预期极少发生。
2. 加强不变式（两条）：
   - **I1**：相邻版本 `change_hash` 不同（原有）；
   - **I2**：已确认区间严格有序且不相交：`v.first_seen_at ≤ v.last_seen_at < next.first_seen_at`。
3. 数据库约束：`UNIQUE (resource_id, variant, partition_key, first_seen_at) WHERE NOT redundant AND NOT conflict`（评审建议，采纳），作为实现层面的保险。
4. 有了 I2，排序只需要 `first_seen_at`；`file_id` 只在唯一约束失效时兜底。

**正确性论证**（严格不同时刻，即规则 0 未命中）：
- 规则 1（看到）：t < n.first_seen_at（n 的定义），把 p.last_seen_at 推到 t 后仍有 `p.last < n.first`，I2 成立；内容不变，I1 成立。
- 规则 2（拆分）：`p.first < t < p.last`；拆出的 p′ 区间在原 p 区间之内，仍小于 n.first；v 夹在 p 和 p′ 之间，内容与两者都不同，I1、I2 成立。
- 规则 3（向前延伸）：未命中规则 2 和规则 0 ⇒ `t > p.last`；n 的起点前移到 t 仍大于 p.last，I2 成立；规则 3 命中时 n 和 p 内容本来不同，I1 成立。
- 规则 4（新版本）：同理 `p.last < t < n.first`，且 h 与 p、n 都不同，I1、I2 成立。

### 1.2 拆分后 `raw.sighting` 仍指向旧 `file_id`（评审 #1.3）

✅ 属实：`raw.sighting` 以 `(file_id, seen_at)` 为键，拆分后 t 之后的确认记录仍挂在 p 上，第二次拆分 p′ 时一条也找不到。

**处理**：`raw.sighting` 改为不依赖 `file_id`，键为 `(resource_id, variant, partition_key, seen_at)`，并存 `change_hash`。拆分时按"版本键 + 内容 + 时间范围"查找，和版本怎么拆无关。

p′ 的其他字段：继承 p 的抓取元信息（`mode`、`fetched_at`、`request_url`、`headers` 等）和 Blob；`version_time = p′.first_seen_at`；新增 `derived_from = p.file_id` 标明来源。

### 1.3 c₋ / c₊ 开闭区间未界定；§5.7"需要时重读包"与 §4.4 矛盾（评审 #1.4）

✅ 属实。明确 `c₋` 取 `seen_at < t`、`c₊` 取 `seen_at > t`（严格）；有了规则 0，`seen_at == t` 不会走到拆分。§5.7 改为"V1 不重读包；找不到确认时间由 §4.4 兜底并标 `start_uncertain`"。

### 1.4 "向前延伸"的下游通知不完整（评审 #1.5）

✅ 三点都属实：
1. `RawBundleLanded` 缺 `variant`、`partition_key` → 补上；
2. 向前延伸影响的是 `[新起点, 原起点]`，原起点可能在包的 `time_range` 之外（跨午夜）→ 事件新增 `affected_from` / `affected_to`，覆盖本包所有新版本、向前延伸、拆分涉及的区间；
3. `land()` 路径（live 迟到、refetch）也可能触发向前延伸或拆分 → 新增轻量事件 `RawTimelineAdjusted{version_key, affected_from, affected_to}`，只在 `land()` 触发规则 2、3 时发；存档包路径仍只发一个 `RawBundleLanded`。

---

## 2. D03 §6 存档包

### 2.1 分批提交后重放不幂等（评审 #2.1）

✅ 属实：§6.1 第 1 步"同哈希的包已存在就直接返回"没看 `complete`，中途失败的包会被当成成功，剩下的成员永远丢失；重放已提交的批次还会把计数算成 0、`bundle_member` 主键冲突。

**处理**：
- `raw.bundle` 增加 `status`（`landing / complete`）、`last_committed_seq`，以及**按批累加**的 `counts` 和 `affected_from/to`；
- 第 1 步只在 `complete` 时直接返回；`landing` 时复用同一 `bundle_id`，从 `last_committed_seq + 1` 续跑（成员顺序 `(archived_at, member_path)` 完全确定）；
- `bundle_member` 写入用 `ON CONFLICT DO NOTHING` 兜底。

评审还提到"中途其他查询会看到半个包的成员"：🔶 我认为**不需要隐藏**。每个成员的落地都是原子的、保持不变式的，任何时刻的时间线都合法；下游以 `RawBundleLanded` 为准开始处理，不会读半成品。

### 2.2 `ContentInspector` 边界与接口清单（评审 #2.2）

✅ 方向确认没问题：`ContentInspector` 定义在 `rawstore.api`，由 ingest 实现并传入，依赖只有 ingest → rawstore。补三处：
1. D03 §14 的 `api/` 清单补 `ContentInspector`、`LandingRequest`、`BundleLandingRequest`；
2. 成员分类需要的文件名集合由 ingest 放进 `BundleLandingRequest.expectedFilenames`（当前 URL + `url_history`），rawstore **不读 catalog**；
3. `forEachNewMember` 同样要求随机读取（S3 实现先落临时文件）；`bundle_member.archived_at` 对 `dictionary`、`unknown` 允许为空。

---

## 3. D02 §6 结果分类与重试

### 3.1 `blocked` 被写成终态，且资源级 / 源站级混用（评审 #3.1）

✅ 属实。处理：
- `blocked` 改为**挂起态**，带 `blocked_scope = SOURCE / RESOURCE`；探针恢复只放行 `SOURCE`；
- **挂起期间调度器不为该资源生成新任务**（不积压）；
- 恢复时：已过 `deadline_at` 的挂起任务一律 `superseded`，再按资源类型补一轮：
  - `overwrite / rolling / cumulative`：立即生成 1 个任务；
  - `partitioned`：为所有**未定稿**且仍在 API 窗口内的分区生成任务（停机超过 3 天时，靠这一步补回定稿次数）；
  - 补数作业：从断点续跑。

### 3.2 资源级恢复的触发方式；未覆盖的 404（评审 #3.2）

✅ 属实，处理：
- 资源级恢复两种途径：① 启动同步配置时发现该资源的关键配置（`url`、`url_template`、`source`）哈希变了，自动解除；② `IngestFacade.resume(resourceId)` 手动解除；
- 任务**不固化 URL**，执行时按当前配置重新生成；
- `list-file-versions` 返回 404 / 410 → 接口异常：按瞬时错误有限重试，用尽后告警并暂停该补数作业；
- `param_api` 只有命中资源配置的 `request_rejection`（例如 `status: 400` 且正文含 `out of valid range`）才算 `REQUEST_REJECTED`；其余 404 / 410 按 `RESOURCE_GONE` 处理，避免整个接口下线后被静默跳过。

### 3.3 cron 类资源的重试截止（评审 #3.3）

✅ 采纳：`deadline_at` 在**生成任务时**按计划时间算好写入任务表（固定间隔 `scheduled_at + every`；cron 用 `CronExpression.next(scheduled_at)`；补数作业为空）；计算退避时若 `next_attempt_at ≥ deadline_at`，当场标 `superseded`。

### 3.4 `degraded` 没有退出条件（评审 #3.4）

✅ 属实。规定 `degraded` 是滑动窗口的**实时计算结果**：每次计入请求时、以及每分钟定时重算一次，窗口内不再满足"≥ 5 次且失败率 > 50%"就回到 `healthy`。低频源站进不了 `degraded` 是可接受的：它们靠"连续 10 次失败 → `down`"兜底（评审结论一致）。

---

## 4. D01 / 其他

### 4.1 `revisions: none` 的判断与运行期防线（评审 #4.1）

✅ 采纳，两点：
1. 判断依据必须同时包含**相邻两天**的文件对比（防"临时数次日修订"）和**较长跨度**的对比。`immd.daily_passenger` 已满足：样本里相邻两天的存档文件前者是后者的前缀，2021-06 存档与当前文件逐行一致；
2. 给 D04 立约束：`none` 的增量解析必须先做**前缀断言**（新文件的前 N 行与上一版一致，N = 上一版行数，比较规范化后的内容）；不一致 → 告警并自动退回整份解析 + upsert。

### 4.2 D02 漏了 `variant`；"新 schema 时抓非主变体"链路不存在（评审 #4.2）

✅ 属实（RV01 #1.5b 落实有误）。处理：
1. D02 §2.1 `FetchTask`、`idempotency_key` 和 §11.1 补 `variant`；
2. 🔶 链路问题：我不新增 process → ingest 的通知，而是**简化规则**：非主变体每周一次 + 可通过 `IngestFacade` 手动触发；删掉 D01 §2.3 里"主变体出现新 schema 版本时再抓一次"。schema 变化本来就要人工更新配置，那时顺手触发一次即可，不值得为此建跨模块链路。

### 4.3 RV01 #5.3 漏改；小处同步（评审 #4.3）

✅ 全部属实：
- D01 §9 `catalog.ref_alias` 和 `docs/reference/control_points.md` 的 7 条别名改 `source → dataset`；
- D00 §5.1 `HttpFileConnector` 描述与 D02 §1.2 同步；
- D02 §7 `min_records`：CSV 统计表头之后的**非空行**；JSON 需配 `records_path`（如 `$.dataSet`），没配时只检查非空；快照型默认值只作用于 CSV。

---

## 5. 修改计划

| 批次 | 内容 | 涉及文档 |
|---|---|---|
| A 时间线（编码前必须） | §1 全部：规则 0、I1 / I2、唯一约束、`raw.sighting` 改键、p′ 元信息、c₋/c₊ 严格、§5.7 修正、事件补字段与 `RawTimelineAdjusted` | D03、D00 §7.3 |
| B 存档包 | §2 全部：`status` / 断点续跑 / 按批计数、`expectedFilenames`、api 清单、`forEachNewMember` | D03、D02 §9 |
| C 采集 | §3 全部；§4.2 的 `variant` | D02、D01 §2.3、§7.2 |
| D 其他 | §4.1、§4.3 | D01、D02 §7、D00 §5.1、reference/control_points.md、immd.daily_passenger |

修改完成后各文档升一个版本，修订记录注明"RV02 #编号"。
