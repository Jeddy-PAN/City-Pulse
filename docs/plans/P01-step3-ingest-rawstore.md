# P01 第 3 步实施计划：采集层 + 原始层

| 项目 | 内容 |
|---|---|
| 文档编号 | P01 |
| 日期 | 2026-12-14 |
| 依据 | D01 v0.9、D02 v0.9、D03 v0.5、D09 v0.1 |
| 范围 | 3a 原始层核心（✅ 已完成）、3b live 采集、3c 存档补齐 |
| 状态 | 3a、3b、3c 完成（81 个测试通过）；3c 全天对账待 12-16 |

> 实施计划只写"这一步怎么落地"：拆分、文件、表、测试、验收。设计规则以 D 文档为准；实施中如果改了设计，回写对应 D 文档并在本文"与设计的差异"里记录。

---

## 0. 总览

| 子步骤 | 目标 | 联网 | 状态 |
|---|---|---|---|
| 3a | 原始层：时间线规则、BlobStore、raw 表、事件 | 否 | ✅ 2026-12-14，51 个测试通过 |
| 3b | 采集 live 数据：调度、执行、重试、熔断，天气 5 个资源每 10 分钟抓一次 | 是 | ✅ 2026-12-14，真实采集验证通过 |
| 3c | 存档补齐：下载日包 / 月包，按时间线规则落地，每晚补前一天 | 是 | ✅ 2026-12-15，`verify` 81 个测试通过；真实补数 12-07～12-14 通过，live 版本向前延伸已确认；全天对账待 12-16 |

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
| HTTP 客户端：JDK HttpClient（不包 RestClient，§4.6）；超时、代理、User-Agent | D02 §8 |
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
| catalog 扩展：`ResourceConfig` 增加 `validators`（expectContent / minRecords / minSize）；snapshot 的 CSV 默认 minRecords = 1；`every` 必须整除 1 小时 | RV03 #3.3b、#1.1 |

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
    │   ├── Slots               every 的计划时刻：触发于 slot + offset，scheduled_at 取最近网格点（§2.8.1）
    │   └── Deadlines           every → scheduledAt + every；cron → CronExpression.next(scheduledAt)
    ├── task/
    │   ├── TaskRepository      ops.fetch_task / fetch_log / ingest_watermark
    │   └── TaskStatus          pending / running / failed / succeeded / unchanged / conflict / skipped /
    │                           superseded / quarantined / blocked / dead
    ├── executor/
    │   ├── TaskExecutor        轮询领取 → 执行 → 落地 → 更新状态
    │   ├── Backoff             min(30s × 2^n, 30min) + 抖动，最多 6 次
    │   └── LeaseReaper         lease_until 已过期的 running 任务 → 回到 failed（§2.8.2）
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
| `ops.fetch_task` | task_id、resource_id、variant、mode、partition_key、scheduled_at、deadline_at、**idempotency_key（唯一）**、status、blocked_scope、attempts、next_attempt_at、**lease_until、lease_token**、last_result、last_error、job_id、created_at、updated_at | 索引 `(status, next_attempt_at)`、`(status, lease_until)` |
| `ops.fetch_log` | log_id、task_id、resource_id、source_id、attempt、started_at、duration_ms、http_status、result、landing_outcome、bytes、file_id、error | 每一次请求一行，包括 304 和失败 |
| `ops.ingest_watermark` | resource_id、variant、partition_key、etag、last_modified、last_change_hash、last_new_content_at、**last_live_new_content_at**、last_success_at | 条件请求和新鲜度；更新规则见 §2.8.3 |
| `ops.source_health` | source_id、state、since、consecutive_failures、last_probe_at、reason | 熔断状态，重启后保留 |
| `ops.resource_pause` | resource_id、reason、config_key、paused_at | 资源级暂停（RESOURCE_GONE / ACCESS_DENIED）；config_key 变了自动解除（D02 §6.5） |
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
| `SourceHealthIntegrationTests` | 连续失败 → down → 任务 blocked；探针成功 → 过期任务 superseded + 补 1 个；探针收到 405 也算恢复；`blocked(RESOURCE)` 不被探针恢复，`resume()` 才恢复 | 是 |
| `SlotsTests` | 网格点前后 1 毫秒、±抖动、偏移叠加；cron 最近时刻；`every` 不整除 1 小时被拒 | 否 |
| `WatermarkIntegrationTests` | 先拿到合法 ETag，再遇到带 ETag 的 HTML → quarantined，下次请求仍带**旧** ETag；CONFLICT 同理 | 是 |
| `StopConditionTests` | `stop_after_new_content` 在 HKT 00:00～07:59（UTC 前一天）判断正确；重试期间已满足 → skipped；ARCHIVE 新版本不影响 | 否 / 是 |
| `LeaseIntegrationTests` | 租约过期被回收后，原执行器收尾影响 0 行、不覆盖状态；执行中续租不被回收 | 是 |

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
| 天文台更新时刻和轮询相位重合，出现"刚好错过" | `every: 10m` 对齐到 :00、:10…（§2.8.1）；样本显示数据约在 :08～:09 更新，触发时刻可加固定偏移（如 `every` 网格 + 2 分钟），具体在 3b 实测后定。错过的版本由 3c 每晚补齐；能见度没有存档，接受少量缺失 |
| WSL / 应用不运行期间没有数据 | 4 个有存档的要素由 3c 补；能见度永久缺失（D02 §5.2 已说明） |
| JVM 信任库不含公司代理证书 | Ubuntu JDK 共用系统信任库，已含 Zscaler（D09 §2.1）；天文台本身也未被拦截 |
| 本机时钟偏差影响 `fetched_at` | WSL 时间同步自 Windows；偏差在秒级，对 10 分钟粒度无影响 |

---

### 2.8 实施约定（RV03）

#### 2.8.1 计划时刻与去重

实现时把"按触发时刻算格子"改成了**调度循环每 5 秒插入"当前格子"**（v0.4）：每次 tick 都算一遍当前格子并插入，已存在就被唯一约束跳过。这样提前几毫秒唤醒只会重复插入上一格（无害），下一次 tick 就补上本格，不需要 RV03 #1.1 建议的 `round`，也不依赖每个资源单独的定时器。

| 资源 | `scheduled_at` | `idempotency_key` | `deadline_at` |
|---|---|---|---|
| `every`（须整除 1 小时） | `floor((now − offset) / every) × every`（`offset` 默认 0） | `resource\|variant\|live\|\|scheduled_at` | `scheduled_at + every` |
| `cron` | `(now − 2 分钟, now]` 内的所有 cron 时刻（按 `schedule.zone()`） | 同上 | 下一个 cron 时刻 |
| `runNow` 手动 | now（截断到微秒） | `manual:<uuid>` | 空 |
| 恢复（探针 / resume） | now | `recover:<uuid>` | now + expected_interval |

- 计划时刻只由配置和时间决定，与实例无关，所以多实例同时 tick 也只插入一次；
- 启动后第一次 tick 立即执行，当前格子马上就有任务（RV03 §3 补充 1）；
- 停机期间的格子**不补**（D02 §6.5 不积压），有存档的要素由 3c 补；cron 停机超过 2 分钟错过的时刻也不补；
- 源站 down、资源暂停时不生成新任务。

#### 2.8.2 单次执行与事务

```
Tx1 领取（短事务）
    select … where status in ('pending','failed') and next_attempt_at <= now
      order by next_attempt_at limit :freeSlots for update skip locked
    → 源站 down：status = blocked(SOURCE)，写 fetch_log，结束
    → 停止条件已满足：status = skipped，结束
    → status = running，lease_until = now + 租期，lease_token = 新 UUID；读出水位线
事务外
    SourceLimiter.acquire() → HTTP GET（读超时 60 秒）→ 嗅探 / min_records → ResultClassifier
    执行期间每 60 秒续租（update … where task_id and lease_token）
Tx2 原始层（rawstore 自带事务）
    land / recordSighting / quarantine
Tx3 收尾（短事务）
    update fetch_task … where task_id = :id and status = 'running' and lease_token = :token
    → 影响 0 行（已被回收）：只写 fetch_log，不改其他
    → 否则：写 fetch_log、按 §2.8.3 更新水位线、更新 source_health
```

- `TaskExecutor.execute()` **不加** `@Transactional`；HTTP 和限速等待期间不占数据库连接；
- 租期：live 10 分钟，archive 30 分钟；`LeaseReaper` 每分钟回收 `lease_until < now` 的 running 任务（→ `failed`，计一次 attempt）；
- 每次领取数 ≤ 空闲执行槽（`citypulse.ingest.executor.concurrency`，默认 4）；
- Tx2 已提交、Tx3 前崩溃：任务被回收重试，重试的 `fetched_at` 更晚，内容未变时落为"看到"，不产生错误数据（RV03 §3.2-2）。

#### 2.8.3 水位线更新规则

| 结果 | etag / last_modified | last_change_hash | last_new_content_at | last_live_new_content_at | last_success_at |
|---|---|---|---|---|---|
| NEW_CONTENT（LIVE） | 更新 | 更新 | 更新 | 更新 | 更新 |
| NEW_CONTENT（REFETCH / ARCHIVE） | 不改 | 不改 | 更新 | 不改 | 不改 |
| UNCHANGED（200 看到 / 延伸） | 有新值就更新 | 不改 | 不改 | 不改 | 更新 |
| UNCHANGED（304） | 有新值就更新 | 不改 | 不改 | 不改 | 更新 |
| CONFLICT、quarantined、所有失败 | **不改** | **不改** | 不改 | 不改 | 不改 |

`stop_after_new_content: daily` 用 `last_live_new_content_at` 按 `schedule.zone()` 的日期判断。

#### 2.8.4 异常与状态码分类（沿 cause 链查找）

| 输入 | 结果 |
|---|---|
| `HttpTimeoutException`（含连接超时）、`ConnectException`、`SocketException`、`EOFException`、`ClosedChannelException` | TRANSIENT_ERROR |
| `SSLException` 且 cause 链含 `SocketException` / `EOFException` | TRANSIENT_ERROR |
| 其他 `SSLException`（证书、主机名，含 `CertPathValidatorException`、`SSLPeerUnverifiedException`） | CONFIG_ERROR |
| `UnresolvedAddressException`（`IllegalArgumentException` 子类）、`UnknownHostException` | CONFIG_ERROR |
| 5xx、408、429 | TRANSIENT_ERROR（429 按 Retry-After） |
| 401、403 | ACCESS_DENIED |
| static_file 的 404、410 | RESOURCE_GONE |
| 其他 4xx | REQUEST_REJECTED（不重试）+ warn |
| 200 + 校验不过 | CONTENT_MISMATCH |
| 未预期的其他异常 | TRANSIENT_ERROR + error 日志（有限重试后 dead） |

#### 2.8.5 源站健康

- 计数：TRANSIENT_ERROR 递增；连续 10 次 → down；CONFIG_ERROR 直接 down；NEW_CONTENT / UNCHANGED 清零；资源级结果（REQUEST_REJECTED、RESOURCE_GONE、ACCESS_DENIED、CONTENT_MISMATCH、CONFLICT）不增不减；
- 探针：down 时每 15 分钟对该源站一个固定 URL 资源发 HEAD；DNS、TLS 通过且状态码为 2xx / 3xx / 405 → healthy，计数清零，按 D02 §6.5 恢复 `blocked(SOURCE)`；
- `SourceLimiter` 是进程内限速：**V1 单实例运行**；多实例部署时按实例数下调 `rate_limit` 或改集中式限速。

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
| `BlobStore` 增加 `put(key, Path)`、`copyTo(key, Path)`，`LocalFsBlobStore` 另提供本地路径给 `ZipFile` 直接打开；不把整包读进内存 | RV03 #5.2 |
| 每晚补齐任务（ShedLock 保证只跑一次） | D02 §4 |
| `IngestFacade.backfill(resourceId, from, to)` | D02 §9.4（不用 Spring Batch） |
| 月包按时间戳去重，一个月只下载一次 | D02 §9.1 |

### 3.3 测试与验收

- 单测：成员路径解析（三种文件名）、目录条目、空 CSV 判无效；
- 集成：用 `samples/` 里截取的小日包（放进 `src/test/resources/fixtures/`）跑 `landBundle`；中途抛异常后续跑结果与一次跑完相同；
- 触发方式：本机 `local` profile 开放 `POST /admin/ingest/{resourceId}/backfill?from=&to=`（没有鉴权，只在本机打开）；
- 验收（2026-12-15 修正）：天气文件每 10 分钟内容都会变（文件里的观测时间在变），存档成员几乎都是不同内容，**`extended` 的上限是当天 live 版本数**，不会"远多于 new_versions"。正确的判据：
  - live 没覆盖的日子：`new_versions ≈ data_files`，`extended = 0`；
  - live 覆盖的时段：每个 live 版本被存档成员向前延伸一次（`extended ≈ live 版本数`），`new_versions` 只剩 live 漏掉的时刻；
  - 全程：`split = 0`、`conflict = 0`，时间线无重叠。
  - 2026-12-15 实测：12-14 包 142 new + 2 extended（live 只抓了 17:03、17:10 两次）；12-07～12-13 共 1008 new + 1 seen ✅。全天 live 覆盖的判据待 12-15 的包（12-16 凌晨补齐）

---

## 4. 与设计的差异

| # | 设计 | 实施 | 理由 | 回写 |
|---|---|---|---|---|
| 4.1 | D02 §10：日常采集用 ShedLock `LockingTaskExecutor` 保证只执行一次 | 日常采集**不用 ShedLock**：任务的 `idempotency_key`（含 `scheduled_at`）有唯一约束，多实例同时触发也只插入一条；ShedLock 只用于每晚补齐和维护任务。**前提**：`scheduled_at` 必须是与实例无关的计划时刻——cron 天然满足；`every` 不能按"应用启动时刻 + 间隔"计算（各实例相位不同，唯一约束会失效），改为对齐到网格（`Slots`，如 10 分钟 → :00、:10、:20…） | 少一层锁；唯一约束已经足够，且对重放天然幂等 | ✅ D02 v0.10 §10 |
| 4.2 | D02 §6.3 有 `degraded` | 3b 只有 `healthy` / `down` | 单源站用不上 | 接第二个源站时补 |
| 4.3 | D02 §9.4 补数用 Spring Batch | 简单的按天循环 + `raw.bundle` 断点 | 天气 7 天～1 年的量用不上 Batch | ✅ D02 v0.11 §9.4 |
| 4.4 | D03 §9 内容用流 | 单文件接口用 `byte[]`；**存档包走文件路径**（3c） | 单个文件 KB～MB 级；存档月包可达 20 MB，不能整包进内存（RV03 #5.2） | 已回写 D03 v0.5；3c 完成后补存档部分 |
| 4.5 | D02 §2.1 任务字段 | 增加 `lease_until`、`lease_token`；水位线增加 `last_live_new_content_at`；新增 `ops.resource_pause` | RV03 #2.2、#1.3 | ✅ D02 v0.10 §2.1、§2.2、§6.5 |
| 4.6 | D02 §8 `RestClient` + JDK HttpClient | 直接用 JDK HttpClient | 分类要看原始异常类型（§2.8.4），RestClient 会再包一层 `ResourceAccessException`；且每个请求要自己处理 304 和非 2xx | ✅ D02 v0.10 §8.1 |
| 4.7 | D02 §10 每资源注册定时任务 | 单一调度循环（每 5 秒）生成当前格子 | 配置变更不用重新注册；提前唤醒不漏格（§2.8.1） | ✅ D02 v0.10 §10 |
| 4.8 | §3.2 每晚补齐用 ShedLock | 不引入 ShedLock 库：在 `ops.shedlock` 表上用一条 `insert … on conflict … where lock_until <= now` 实现同样的锁；锁名 `nightly-archive:<日期>`、锁两天，一天只跑一次，当天重启也不重跑 | 只有一处用锁，几行 SQL 足够，少一个依赖；表结构与 ShedLock 兼容，以后可以直接换成库 | ✅ D02 v0.11 §4、§10 |
| 4.9 | D02 §2.1 补数也是 FetchTask（`job_id`） | 存档补数**不走** `ops.fetch_task` / `ops.fetch_log`：断点和统计都在 `raw.bundle`，结果由 `BackfillReport` 返回并写日志 | 补数的单位是"包"，`raw.bundle` 已有状态、断点和计数；再套一层任务表只是重复 | ✅ D02 v0.11 §2.1、§9.4 |
| 4.10 | D03 §5.3 `counts` 一个字段 | 拆成 9 个整数列（`data_files`、`new_versions`…） | 每批用 `set x = x + :n` 原子累加，不用读改写 JSON | ✅ D03 v0.6 §5.3 |
| 4.11 | D03 §6.1 冲突成员登记 | 冲突成员只写 `raw.file(conflict = true)` 并计数，不写 `bundle_member`；存档成员的 `change_hash` = sha256（`hash_scope` 未实现）；`url_history` 未实现，`expectedFilenames` 只有当前 URL 的文件名 | `bundle_member` 只放"新版本"，`forEachNewMember` 不会读到冲突内容；天气资源用不到 `hash_scope` 和 `url_history` | ✅ D03 v0.6 §6.1、D02 v0.11 §9.4；后两项接入需要的数据集时再做 |

---

## 5. 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-14 | 初稿：3a 已完成部分 + 3b、3c 计划 |
| v0.6 | 2026-12-15 | 3c 完成（81 个测试通过，真实补数通过）；§3.3 验收判据修正（`extended` 上限是 live 版本数）；4.3、4.8～4.11 已回写 D02 v0.11、D03 v0.6 |
| v0.5 | 2026-12-14 | 3b 完成，4.1、4.5～4.7 已回写 D02 v0.10；3c 实现：§3.3 加触发方式；§4 新增 4.8～4.11 |
| v0.4 | 2026-12-14 | 3b 实现：§2.8.1 改为调度循环生成当前格子（取代 round）；§2.4 加 `ops.resource_pause`；§4 新增 4.6（不用 RestClient）、4.7（单一调度循环） |
| v0.3 | 2026-12-14 | RV03：新增 §2.8 实施约定（计划时刻与去重、事务与租约、水位线规则、异常分类、源站健康）；§2.2 加 validators；§2.4 加租约字段和 last_live_new_content_at；§2.5 补 5 组测试；§3.2 BlobStore 文件接口；§4 新增 4.5、改 4.4 |
| v0.2 | 2026-12-14 | §4.1 补前提：`every` 的计划时刻对齐网格，否则多实例下唯一约束去重失效；§2.3 新增 `Slots`；§2.7 相位风险同步 |
