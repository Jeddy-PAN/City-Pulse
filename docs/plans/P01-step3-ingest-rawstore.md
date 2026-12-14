# P01 第 3 步实施计划：采集层 + 原始层

| 项目 | 内容 |
|---|---|
| 文档编号 | P01 |
| 日期 | 2026-12-14 |
| 依据 | D01 v0.9、D02 v0.9、D03 v0.5、D09 v0.1 |
| 范围 | 3a 原始层核心（✅ 已完成）、3b live 采集、3c 存档补齐 |
| 状态 | 3a 完成；3b、3c 待评审后实施 |

> 实施计划只写"这一步怎么落地"：拆分、文件、表、测试、验收。设计规则以 D 文档为准；实施中如果改了设计，回写对应 D 文档并在本文"与设计的差异"里记录。

---

## 0. 总览

| 子步骤 | 目标 | 联网 | 状态 |
|---|---|---|---|
| 3a | 原始层：时间线规则、BlobStore、raw 表、事件 | 否 | ✅ 2026-12-14，51 个测试通过 |
| 3b | 采集 live 数据：调度、执行、重试、熔断，天气 5 个资源每 10 分钟抓一次 | 是 | 待实施 |
| 3c | 存档补齐：下载日包 / 月包，按时间线规则落地，每晚补前一天 | 是 | 待实施 |

每个子步骤结束时：`./mvnw verify` 全部通过 → 提交 → 再进入下一步。

---

## 1. 3a 原始层核心（已完成）

| 交付 | 说明 |
|---|---|
| `V2__raw.sql` | `raw.blob`、`raw.file`、`raw.sighting`、`raw.quarantine`；时间线唯一索引 |
| `TimelineDecider` | 规则 0～4 纯函数（D03 §4.2） |
| `RawStoreService` | `land`、`recordSighting`、`quarantine`、`open`、`versions` |
| `LocalFsBlobStore`、`Codec`、`KeyLayout` | 临时文件 + 原子移动；zstd；HKT 路径 |
| 事件 | `RawFileLanded`、`RawTimelineAdjusted`、`RawFileQuarantined` |
| 测试 | 36 个：规则单测 14、随机不变式 2、BlobStore 7、路径 4、集成 9 |

验证依据：实现前用 Python 模型跑了 2 万组随机到达顺序（约 15 万次落地），不变式 I1 / I2 无一违反；全部内容为确认记录时，最终时间线与到达顺序无关。

---

## 2. 3b live 采集

### 2.1 目标

`./mvnw spring-boot:run -Dspring-boot.run.profiles=local` 之后，`hko.regional_weather` 的 5 个资源每 10 分钟抓取一次，内容变化时在 `raw.file` 产生新版本，每次请求都记入 `ops.fetch_log`。

### 2.2 范围

| 做 | 依据 |
|---|---|
| `V3__ops.sql`（§2.4） | D02 §2、§11.3 |
| HTTP 客户端：`RestClient` + JDK HttpClient；超时、代理、User-Agent | D02 §8 |
| 按源站限速：每源站一个令牌桶（rps）+ 信号量（concurrency） | D01 §2.1 |
| 调度：按 catalog 为每个 active 资源动态注册定时任务，生成任务时算 `deadline_at` | D02 §2.1、§10 |
| 执行器：`FOR UPDATE SKIP LOCKED` 领取任务；虚拟线程执行 | D02 §10 |
| `HttpFileConnector`（`access: static_file`） | D02 §1.2 |
| 条件请求：按水位线带 `If-None-Match` / `If-Modified-Since` | D02 §3.1 |
| 内容校验：`expect_content` 嗅探、`min_records`（snapshot 的 CSV 默认 1） | D02 §7 |
| 结果分类 → 任务状态；退避重试、截止 → `superseded`；429 `Retry-After` | D02 §6.1、§6.2、§6.4 |
| 源站健康：`healthy` / `down` + 专用探针 | D02 §6.3（简化） |
| 挂起与恢复：`down` 期间不生成任务；恢复时过期任务 `superseded`，补 1 个任务 | D02 §6.5（简化） |
| `IngestFacade.runNow(resourceId)`、`resume(resourceId)` | D02 §13 |
| 开关 `citypulse.ingest.enabled`：默认 false，`local` profile 为 true | 2026-12-14 决定 |

| 不做（之后再加） | 原因 |
|---|---|
| `ParamApiConnector`、`hash_scope`、`partitioned` 分区与定稿 | 天气没有 param_api；接航班时做 |
| 非主变体（tc）抓取 | 处理层需要中文标签时再加 |
| `degraded` 状态 | 只有一个源站在跑 |
| `RESOURCE_GONE` 触发 CKAN 同步 | 先告警；CKAN 同步以后做 |
| Prometheus 指标细化 | 先打日志 + `fetch_log`，D09 §7 再做 |

### 2.3 组件（`ingest/internal/`）

```
ingest/
├── api/IngestFacade           runNow(resourceId)、resume(resourceId)
└── internal/
    ├── IngestProperties        enabled、poll-interval、执行并发、重试参数
    ├── http/
    │   ├── HttpClients         按 tls_profile 创建 JDK HttpClient（V1 只有 default：JVM 信任库）
    │   └── FetchResponse       状态码、响应头、正文、最终 URL、耗时
    ├── ratelimit/SourceLimiter 每源站令牌桶 + 信号量
    ├── schedule/
    │   ├── IngestScheduler     启动时按 catalog 注册 TaskScheduler 任务；每次触发 → 插入 FetchTask
    │   ├── Slots               every 的计划时刻对齐到网格：floor(now / every) × every（按 epoch，HKT 与 UTC 结果相同）
    │   └── Deadlines           every → scheduledAt + every；cron → CronExpression.next(scheduledAt)
    ├── task/
    │   ├── TaskRepository      ops.fetch_task / fetch_log / ingest_watermark
    │   └── TaskStatus          pending / running / failed / succeeded / unchanged / conflict / skipped /
    │                           superseded / quarantined / blocked / dead
    ├── executor/
    │   ├── TaskExecutor        轮询领取 → 执行 → 落地 → 更新状态
    │   ├── Backoff             min(30s × 2^n, 30min) + 抖动，最多 6 次
    │   └── StaleTaskReaper     running 超过 5 分钟（进程崩溃）→ 回到 failed
    ├── connector/HttpFileConnector
    ├── validate/
    │   ├── ContentSniffer      html / json / zip / csv
    │   └── RecordCounter       CSV 表头之后的非空行
    ├── classify/ResultClassifier  异常 / 状态码 / 校验结果 → D02 §6.1 结果类型
    └── health/
        ├── SourceHealth        healthy / down；连续失败计数
        └── HealthProbe         down 时每 15 分钟：TLS 握手 + HEAD
```

一次执行的流程：

```
领取任务（SKIP LOCKED，status → running）
 → 源站 down？ → blocked(SOURCE)
 → 执行前检查（stop_after_new_content 当天已满足 → skipped）
 → 限速 → 读水位线，带条件请求头 → HTTP GET
 → 分类：
    304              → rawstore.recordSighting → unchanged
    200 + 校验通过    → rawstore.land（change_hash = sha256）→ succeeded / unchanged / conflict
    200 + 校验不过    → rawstore.quarantine → quarantined
    其他             → 按 D02 §6.1 分类：重试 / skipped / blocked / dead / superseded
 → 写 fetch_log、更新水位线、更新源站健康（同一事务）
```

### 2.4 `V3__ops.sql`（草案）

| 表 | 主要字段 | 说明 |
|---|---|---|
| `ops.fetch_task` | task_id、resource_id、variant、mode、partition_key、scheduled_at、deadline_at、**idempotency_key（唯一）**、status、blocked_scope、attempts、next_attempt_at、last_result、last_error、job_id、created_at、updated_at | 索引 `(status, next_attempt_at)` |
| `ops.fetch_log` | log_id、task_id、resource_id、source_id、attempt、started_at、duration_ms、http_status、result、landing_outcome、bytes、file_id、error | 每一次请求一行，包括 304 和失败 |
| `ops.ingest_watermark` | resource_id、variant、partition_key、etag、last_modified、last_change_hash、last_new_content_at、last_success_at | 条件请求和新鲜度 |
| `ops.source_health` | source_id、state、since、consecutive_failures、last_probe_at、reason | 熔断状态，重启后保留 |
| `ops.shedlock` | ShedLock 标准表 | 只给 3c 的每晚任务和维护任务用（§4.1） |

### 2.5 测试

| 测试 | 内容 | Docker |
|---|---|---|
| `BackoffTests`、`DeadlinesTests` | 退避序列、上限、抖动范围；`every` / cron 的截止时间（含 09:30～12:30 每小时、跨日） | 否 |
| `ContentSnifferTests`、`RecordCounterTests` | HTML 伪装 CSV、BOM、只有表头、末尾空行 | 否 |
| `ResultClassifierTests` | 200 / 304 / 404 / 408 / 410 / 429 / 5xx / 超时 / SSL / DNS → 结果类型 | 否 |
| `SourceLimiterTests` | rps 与并发上限 | 否 |
| `IngestExecutorIntegrationTests` | JDK HttpServer 模拟源站 + Testcontainers：首次 200 → 新版本；带 ETag 再请求 → 304 → unchanged；内容变化 → 新版本；500 后 200 → 重试成功；HTML → quarantined；只有表头 → quarantined；404 → blocked(RESOURCE)；超过截止 → superseded | 是 |
| `IngestSchedulerIntegrationTests` | 同一 `scheduled_at` 生成两次只插入一个任务；开关关闭时不注册 | 是 |
| `SourceHealthIntegrationTests` | 连续失败 → down → 任务 blocked；探针成功 → 过期任务 superseded + 补 1 个 | 是 |

测试用的资源不走仓库里的 `datasets/`：测试在启动前生成一个临时注册表目录（源站指向 `localhost`、URL 指向模拟服务器的端口），通过 `@DynamicPropertySource` 设置 `citypulse.catalog.root`。

### 2.6 验收

1. `./mvnw verify` 全部通过；
2. 本机运行至少 1 小时后：

```sql
-- 每个资源每小时约 6 个新版本（天气每 10 分钟更新）
select resource_id, count(*) versions, min(first_seen_at), max(last_seen_at)
from raw.file where not conflict group by resource_id order by 1;

-- 请求结果分布：应以 NEW_CONTENT 为主，夹杂少量 UNCHANGED（304 或内容未变）
select resource_id, result, count(*) from ops.fetch_log group by 1, 2 order by 1, 2;
```

3. `data/raw/hko.regional_weather/` 下按 `dt=` 分目录的 `.csv.zst` 文件；
4. 关掉网络或改错一个 URL，能看到 `fetch_log` 记下失败、任务重试或 `blocked`，恢复后继续抓取。

### 2.7 风险

| 风险 | 应对 |
|---|---|
| 天文台更新时刻和轮询相位重合，出现"刚好错过" | `every: 10m` 对齐到 :00、:10…（§4.1）；样本显示数据约在 :08～:09 更新，触发时刻可加固定偏移（如 `every` 网格 + 2 分钟），具体在 3b 实测后定。错过的版本由 3c 每晚补齐；能见度没有存档，接受少量缺失 |
| WSL / 应用不运行期间没有数据 | 4 个有存档的要素由 3c 补；能见度永久缺失（D02 §5.2 已说明） |
| JVM 信任库不含公司代理证书 | Ubuntu JDK 共用系统信任库，已含 Zscaler（D09 §2.1）；天文台本身也未被拦截 |
| 本机时钟偏差影响 `fetched_at` | WSL 时间同步自 Windows；偏差在秒级，对 10 分钟粒度无影响 |

---

## 3. 3c 存档补齐

### 3.1 目标

手动补最近 7 天的天气存档，结果以"向前延伸"为主，只有 live 漏掉的内容产生新版本（验证 RV01 #3.2）；之后每晚 02:00 HKT 自动补前一天。

### 3.2 范围

| 做 | 依据 |
|---|---|
| `V4__bundle.sql`：`raw.bundle`、`raw.bundle_member`；`raw.file.bundle_id` 外键 | D03 §5.3、§5.4 |
| `ArchiveConnector`：按天 `list-file-versions` → 取 `timestamps-zip` → `get-file` | D02 §9.1 |
| `RawStore.landBundle`：ZipFile 随机读取、按 `(archived_at, member_path)` 排序、跳过目录条目、两种字典文件名、每 1,000 个成员一批、断点续跑 | D03 §6 |
| `ContentInspector`（ingest 实现）：change_hash = sha256；`min_records` 判无效 | D03 §9 |
| `RawStore.open` 支持包内成员；`forEachNewMember` | D03 §9 |
| 每晚补齐任务（ShedLock 保证只跑一次） | D02 §4 |
| `IngestFacade.backfill(resourceId, from, to)` | D02 §9.4（不用 Spring Batch） |
| 月包按时间戳去重，一个月只下载一次 | D02 §9.1 |

### 3.3 测试与验收

- 单测：成员路径解析（三种文件名）、目录条目、空 CSV 判无效；
- 集成：用 `samples/` 里截取的小日包（放进 `src/test/resources/fixtures/`）跑 `landBundle`；中途抛异常后续跑结果与一次跑完相同；
- 验收：`backfill(temperature, D-7, D-1)` 后 `raw.bundle.counts` 中 `extended` 远多于 `new_versions`；`raw.file` 的时间线没有冲突告警以外的异常。

---

## 4. 与设计的差异

| # | 设计 | 实施 | 理由 | 回写 |
|---|---|---|---|---|
| 4.1 | D02 §10：日常采集用 ShedLock `LockingTaskExecutor` 保证只执行一次 | 日常采集**不用 ShedLock**：任务的 `idempotency_key`（含 `scheduled_at`）有唯一约束，多实例同时触发也只插入一条；ShedLock 只用于每晚补齐和维护任务。**前提**：`scheduled_at` 必须是与实例无关的计划时刻——cron 天然满足；`every` 不能按"应用启动时刻 + 间隔"计算（各实例相位不同，唯一约束会失效），改为对齐到网格（`Slots`，如 10 分钟 → :00、:10、:20…） | 少一层锁；唯一约束已经足够，且对重放天然幂等 | 3b 完成后改 D02 §10 |
| 4.2 | D02 §6.3 有 `degraded` | 3b 只有 `healthy` / `down` | 单源站用不上 | 接第二个源站时补 |
| 4.3 | D02 §9.4 补数用 Spring Batch | 简单的按天循环 + `raw.bundle` 断点 | 天气 7 天～1 年的量用不上 Batch | 3c 完成后改 D02 §9.4 |
| 4.4 | D03 §9 内容用流 | `byte[]` | 单个文件 KB～MB 级（已记入 D03 v0.5） | 已回写 |

---

## 5. 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-14 | 初稿：3a 已完成部分 + 3b、3c 计划 |
| v0.2 | 2026-12-14 | §4.1 补前提：`every` 的计划时刻对齐网格，否则多实例下唯一约束去重失效；§2.3 新增 `Slots`；§2.7 相位风险同步 |
