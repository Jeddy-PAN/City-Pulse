# D03 原始层设计

| 项目 | 内容 |
|---|---|
| 文档编号 | D03 |
| 版本 | v0.6（初稿） |
| 日期 | 2026-12-15 |
| 上游文档 | D00 总体架构（ADR-004）、D02 采集层 |
| 下游文档 | D04 处理层、D05 数据模型、D09 部署与运维 |
| 状态 | 初稿，待评审 |

> 本文只写通用规则（D00 §0.1）。出现的具体数据集只作示例，标为"示例"。

---

## 0. 范围与边界

**原始层（rawstore 模块）负责**：把采集层交来的内容**原样、可验证、可追溯**地保存下来，并维护每个资源的**版本时间线**。

| 做 | 不做 |
|---|---|
| 按调用方给的 `change_hash` 维护版本时间线：新版本 / 看到 / 向前延伸 / 拆分（§4） | 发 HTTP 请求；计算 `change_hash`（采集层，D02 §3.2） |
| 压缩、存储、读取原始字节（§8、§9） | 解析业务字段、计算 schema 指纹（处理层 D04） |
| 解开存档包、登记包内成员（§6） | 记录解析成功 / 失败（处理层 D04 自己的表） |
| 隔离内容校验不过的正文（§11） | 判断数值是否合理 |
| 发出落地事件（§7） | 写 Staging / Core |

**输入**：采集层调用 `RawStore` 接口（§9）。
**输出**：对象存储里的文件 + `raw.*` 清单表 + 事件。

> 与 D02 v0.5 的分工调整：原来"哈希相同就丢弃"由采集层判断，现在**由原始层判断**，因为版本时间线只在原始层；存档包的解包登记也从采集层移到原始层。D02 已同步（v0.6）。v0.3 起 `change_hash` 改由调用方计算，原始层只当不透明值比较，不解析任何内容（RV01 #3.6）。

---

## 1. 设计原则

| # | 原则 | 说明 |
|---|---|---|
| R1 | 原样保存 | 存的是源站返回的原始字节（压缩只是可逆编码），不做任何清洗 |
| R2 | 只追加 | 清单表只有少数时间字段可以更新（§5.5）；其余写入后不再修改 |
| R3 | 内容寻址 | 以原始字节的 SHA-256 作为内容身份；同一资源里相同内容只存一份 |
| R4 | 逻辑与物理分开 | "某资源在某时刻有一个版本"（逻辑）和"字节存在哪里"（物理）是两件事，分两类表 |
| R5 | 落地幂等 | 同一内容重复落地（重试、重放）不会产生重复版本 |
| R6 | 存储可替换 | 只依赖 `BlobStore` 接口（S3 语义），V1 本地文件系统，以后换 SeaweedFS / S3 不改业务代码（ADR-004） |

---

## 2. 核心概念

| 概念 | 含义 |
|---|---|
| **Blob** | 一份物理存储的字节（可能压缩过），由 `(resource_id, sha256)` 唯一确定 |
| **版本（RawFile）** | 某资源在某个**版本时间**出现了与前一版本不同的内容。一个版本指向一份 Blob，或指向某个存档包里的一个成员 |
| **版本键** | `(resource_id, variant, partition_key)`：版本时间线按它分开维护。非分区资源的 `partition_key` 为空；没有语言变体的资源 `variant` 为 `default` |
| **内容时间** `t` / `version_time` | 一份内容落地时的时间：存档模式取 `archived_at`（包内文件名上的时间），其余取 `fetched_at`。创建版本时写入 `version_time`，之后不变；时间线排序用 `first_seen_at`（§4.1） |
| **看到（sighting）** | 再次拿到与当前版本相同的内容（或 304），只更新该版本的 `last_seen_at`；live / refetch 的每次看到记入 `raw.sighting`（§5.7） |
| **向前延伸** | 拿到与**后一个**版本相同、但时间更早的内容（典型：存档补数），把该版本的 `first_seen_at` 前移（§4.2） |
| **存档包（Bundle）** | data.gov.hk 存档 API 返回的日包 / 月包，整包作为一份 Blob 保存 |
| **包内成员** | 存档包里的一个文件；**不单独存储**，通过"包 + 成员路径"读取 |

版本的有效区间和已确认区间见 §4.1。

---

## 3. 标识与哈希

| 标识 | 计算方式 | 用途 |
|---|---|---|
| `sha256` | 原始字节（**压缩前**）的 SHA-256 | 物理去重、完整性校验、溯源 |
| `change_hash` | **由调用方提供**：live / refetch 由采集层按 `hash_scope` 计算（D02 §3.2）；存档成员由 `landBundle` 传入的 `ContentInspector` 计算（§6.1）。原始层只当作不透明字符串比较 | 判断是不是新版本 |
| `file_id` | UUIDv7（按时间有序） | 版本主键，事件和 Core 层的 `source_file_id` 引用它 |
| `bundle_id` | UUIDv7 | 存档包主键 |

`change_hash` 相同而 `sha256` 不同时（例如只有服务端生成时间变了），按"看到"处理，正文丢弃。

---

## 4. 版本时间线与去重

### 4.1 时间线与不变式

- 每个版本键 K 有一条时间线：K 下 `redundant = false` 且 `conflict = false` 的版本，按 `first_seen_at` 排序；
- 版本 v 的**有效区间**是 `[v.first_seen_at, 下一个版本的 first_seen_at)`；`[first_seen_at, last_seen_at]` 是**已确认区间**，其后到下一个版本之间是"不确定期"（处理快照型数据时有用，D04）；
- **不变式**（§4.2 的规则保证，§4.3 给出论证）：
  - **I1**：时间线上相邻两个版本的 `change_hash` 一定不同；
  - **I2**：已确认区间严格有序、互不相交：`v.first_seen_at ≤ v.last_seen_at < 下一个版本的 first_seen_at`；
- 数据库约束：`UNIQUE (resource_id, variant, partition_key, first_seen_at) WHERE NOT redundant AND NOT conflict`。有了 I2，排序只靠 `first_seen_at`；`file_id` 只在约束失效时兜底，不参与正常排序（RV02 #1.1）。

### 4.2 落地规则

新内容 x（版本键 K、内容时间 t、`change_hash` h）落地时，在 K 的时间线上取：

- p = `first_seen_at ≤ t` 的最后一个版本；
- n = `first_seen_at > t` 的第一个版本。

按顺序判断，命中一条即停：

| # | 条件 | 动作 | 结果 |
|---|---|---|---|
| 0 | **同刻冲突**：p 存在、`h != p.change_hash`，且 t 等于 `p.first_seen_at` 或 `p.last_seen_at`，或 `raw.sighting` 里 K 在 t 时刻有其他内容的确认 | 不进时间线：Blob 照常保存，登记 `raw.file(conflict = true)`；发 `RawFileQuarantined(stage = timeline, reason = SAME_INSTANT_CONFLICT)` | `CONFLICT` |
| 1 | p 存在且 `p.change_hash == h` | **看到**：`p.last_seen_at = max(p.last_seen_at, t)`；live / refetch 记 `raw.sighting` | `UNCHANGED` |
| 2 | p 存在且 `p.first_seen_at < t < p.last_seen_at` | **拆分**（§4.5） | `NEW_CONTENT` |
| 3 | n 存在且 `n.change_hash == h` | **向前延伸**：`n.first_seen_at = t`；不新建版本 | `UNCHANGED`（计为 extended） |
| 4 | 其他 | **新版本** v：`first_seen_at = last_seen_at = version_time = t` | `NEW_CONTENT` |

- **规则 0 的理由**：同一时刻观察到两份不同内容，无法判断谁先谁后（典型：live 抓取时间恰好落在整分钟，和存档的分钟级时间戳重合）。保留先到的、把后到的留作证据并告警，比按写入顺序随机排序可靠；预期极少发生；
- **规则 3 是关键**：存档补数大多是 live 已拿到内容的"更早一次看到"（存档版本时间通常比 live 抓取时间早几分钟）。只把区间起点前移，不产生重复版本，处理层也不用重算（RV01 #3.2）；
- 新版本的字节在本资源里已存过（同 `sha256` 的 Blob）时直接引用，不再写一份；
- 正常落地不产生 `redundant`；这个字段只留给维护任务修复历史数据（§10）。

### 4.3 不变式论证

规则 0 未命中时，t 与 p 的两个端点都不相等，所以只有四种位置关系：

| 规则 | t 的位置 | I1 | I2 |
|---|---|---|---|
| 1 看到 | `p.first < t < n.first` | 内容不变 | `p.last` 推到 t，仍 `< n.first` |
| 2 拆分 | `p.first < t < p.last` | v 与 p、p′ 内容都不同 | p、v、p′ 都在原 p 区间内，仍 `< n.first` |
| 3 向前延伸 | `p.last < t < n.first`（未命中规则 2 和 0） | n 与 p 本来不同 | n 起点前移到 t，仍 `> p.last` |
| 4 新版本 | `p.last < t < n.first` | h 与 p、n 都不同 | v 区间是单点 t，夹在两者之间 |

p 或 n 不存在时，对应的比较自动成立。

### 4.4 示例

> 示例（覆盖式资源，数据每 10 分钟一变）：
> - live 在 10:09 拿到 A、10:19 拿到 B → 两个版本 A[10:09]、B[10:19]；
> - 当晚补齐：存档里 10:08 的 A → 后邻居是 A，向前延伸为 A[10:08]；10:18 的 B → 同理延伸为 B[10:18]；
> - 存档里还有 live 漏掉的 10:28 的 C → 前后邻居都不同，新版本 C[10:28]。
>
> 每晚只有真正漏掉的内容产生新版本和事件。

### 4.5 拆分

规则 2 说明真实序列是"p 的内容 → x → 又回到 p 的内容"。只更新时间会丢掉"变回去"的那一次，所以要拆分：

1. 在 `raw.sighting` 里按**版本键 + p 的 `change_hash`** 查 p 区间内的确认时间：c₋ = `seen_at < t` 的最后一次，c₊ = `seen_at > t` 的最早一次（**严格不等**）；
2. p 的 `last_seen_at` 截断为 c₋（没有就取 `p.first_seen_at`）；
3. 新建 v(x)：`first_seen_at = last_seen_at = t`；
4. 为 p 的内容新建 p′：`first_seen_at = c₊`（没有就取原 `p.last_seen_at` 并标 `start_uncertain = true`），`last_seen_at = 原 p.last_seen_at`，`version_time = p′.first_seen_at`；引用同一 Blob，继承 p 的抓取元信息（`mode`、`fetched_at`、`archived_at`、`request_url`、`headers` 等），`derived_from = p.file_id`；
5. v 和 p′ 都发 `RawFileLanded`。

因为 `raw.sighting` 不按 `file_id` 记，拆分后的版本再次被拆分时仍能找到确认时间（RV02 #1.2）。拆分很少发生（补进来的内容恰好插在已确认区间中间才会触发），但必须处理，否则会静默丢失一次真实变化。

### 4.6 并发与锁

- 同一 K 的落地串行：事务里先 `pg_advisory_xact_lock(k)`，`k` = SHA-256(`resource_id|variant|partition_key`) 前 8 字节转 `long`（**不用** `String.hashCode()`，32 位冲突太多）；
- 存档包内的成员按 `(archived_at, member_path)` 顺序逐个落地（§6.1）。

### 4.7 304 与"看到"

采集层收到 304 时没有正文，调用 `recordSighting(K, seenAt)`，等同规则 1：更新 K 当前最新版本的 `last_seen_at`，并记 `raw.sighting`。

### 4.8 物理去重的范围

物理去重限定在**同一资源内**（键是 `(resource_id, sha256)`）。不同资源碰巧内容相同时各存一份：这种情况很少，换来的是每份 Blob 只属于一个资源，归属和删除都简单。

---

## 5. 清单表（概念级）

**表结构以 `java/src/main/resources/db/migration/V2__raw.sql` 为准**（2026-12-14 起；rawstore 的内部表不放进 D05，D05 只管 Staging / Core / Mart）。所有表在 `raw` schema 下，**只有 rawstore 写**（D00 §6.1）。

### 5.1 `raw.blob` 物理对象

| 字段 | 说明 |
|---|---|
| `blob_id` | 主键 |
| `resource_id`、`sha256` | 唯一键 |
| `storage_key` | `BlobStore` 里的 key（§8.2） |
| `size_original` / `size_stored` | 压缩前 / 后大小 |
| `codec` | `zstd` / `none` |
| `media_type` | 嗅探到的类型（csv / json / zip …） |
| `stored_at` | 写入时间 |

### 5.2 `raw.file` 版本

| 字段 | 说明 |
|---|---|
| `file_id` | 主键 |
| `resource_id`、`variant`、`partition_key` | 版本键（无语言变体时 `variant = default`） |
| `version_time` | 创建该版本时的内容时间（§2），之后不变 |
| `sha256`、`change_hash` | §3 |
| `location_kind` | `blob` / `bundle_member` |
| `blob_id` 或 `bundle_id` + `member_path` | 二选一 |
| `mode` | live / refetch / archive |
| `fetched_at`、`archived_at`、`published_at` | 三种时间（D00 §4.3）；`published_at` 取 Last-Modified，没有为空 |
| `request_url`、`final_url`、`http_status`、`headers` | 抓取元信息（D02 §11.1）；包内成员取包的 |
| `bom`、`sniffed_type` | 轻量校验结果 |
| `first_seen_at` / `last_seen_at` | 已确认区间的起止（§4.1）；时间线按 `first_seen_at` 排序 |
| `start_uncertain` | 拆分产生的版本找不到确切起点时为 true（§4.5） |
| `derived_from` | 拆分产生的 p′ 指向原版本（§4.5） |
| `conflict` | 同刻冲突的内容为 true，不进入时间线（§4.2 规则 0） |
| `redundant` | 只由维护任务设置（§4.2、§10） |
| `config_revision` | 落地时生效的配置版本（D00 §13.1） |

### 5.3 `raw.bundle` 存档包

| 字段 | 说明 |
|---|---|
| `bundle_id` | 主键 |
| `resource_id`、`sha256` | 唯一键（同一个包重复下载只登记一次） |
| `period`、`bundle_timestamp` | `D` / `M`，以及包的时间戳 |
| `blob_id` | 整包的 Blob |
| `fetched_at`、`request_url` | 下载信息 |
| `status` | `landing` / `complete`（§6.1） |
| `last_committed_seq` | 已提交的最后一个成员序号，用于断点续跑 |
| 计数列 | 成员统计（按批累加）：`data_files`、`new_versions`、`extended`、`split`、`conflict`、`seen`、`invalid`、`dictionary`、`unknown`。拆成 9 个整数列而不是一个 JSON 字段，每批用 `set x = x + :n` 原子累加（V4__bundle.sql） |
| `affected_from` / `affected_to` | 受影响区间（按批累加，§7） |
| `time_range` | 包内数据成员的 `archived_at` 范围 |

### 5.4 `raw.bundle_member` 包内成员

**只登记有意义的成员**：产生了新版本的数据文件、无效文件、字典文件、无法识别的文件。只算"看到"或"向前延伸"的成员不逐条登记，计入 `raw.bundle.counts`；目录条目直接跳过（§6.2）。

> 示例：`hko.regional_weather` 2023-07 气温月包有 22,341 个文件、4,454 个不同内容，只登记约 4,455 条（含字典），而不是 2.2 万条。

| 字段 | 说明 |
|---|---|
| `bundle_id`、`member_path` | 主键 |
| `kind` | `data` / `invalid` / `dictionary` / `unknown` |
| `archived_at` | 从文件名解析（§6.2）；`dictionary` 按日期解析，`unknown` 可为空 |
| `sha256`、`size` | 成员内容 |
| `file_id` | `kind=data` 时指向它产生的版本 |

### 5.5 可变字段

写入后只有下面几个字段会更新，其他一律不改（R2）：

| 字段 | 怎么变 |
|---|---|
| `raw.file.first_seen_at` | 只会前移（向前延伸，§4.2 规则 3） |
| `raw.file.last_seen_at` | 只会后移；唯一例外是拆分时截断（§4.5） |
| `raw.file.redundant` | 只由维护任务设置（§10） |
| `raw.bundle.status`、`last_committed_seq`、`counts`、`affected_from/to` | 落地过程中按批推进，`complete` 后不再改 |

修正错误数据的方式是新增记录，而不是改旧记录。

### 5.6 `raw.quarantine` 隔离记录

见 §11。

### 5.7 `raw.sighting` 确认记录

| 字段 | 说明 |
|---|---|
| `resource_id`、`variant`、`partition_key`、`seen_at` | 主键（版本键 + 时间，**不含 `file_id`**） |
| `change_hash` | 这次看到的内容 |
| `mode` | live / refetch（304 也记，内容取当时的最新版本） |

- 只记 live / refetch 的每次"看到"，用于同刻冲突判断（§4.2 规则 0）、拆分时找确认时间（§4.5）和统计"未变化比例"；
- 按版本键而不是 `file_id` 记，版本被拆分后记录仍然有效（RV02 #1.2）；
- 存档包里的重复成员不逐条记（体积太大）。**V1 不重读包**：拆分时找不到确认时间，由 §4.5 兜底并标 `start_uncertain`（RV02 #1.3）；
- 量级：每个资源每次轮询一行（例如 10 分钟一轮约 144 行 / 天）；长期体积见 D03-Q5。

---

## 6. 存档包

### 6.1 落地步骤

采集层下载整包后调用 `landBundle(request, inspector)`（§9）。`inspector` 是调用方提供的 `ContentInspector`：给一个成员的字节，返回 `change_hash` 和是否有效（例如只有表头的空 CSV 无效）。成员分类需要的文件名集合也由调用方放进 `request.expectedFilenames`（当前 URL 和 `url_history` 中的文件名）。原始层**不解析内容，也不读 catalog**（RV01 #3.6、RV02 #2.2）。

1. 计算整包 `sha256`，查 `raw.bundle`：
   - 已有且 `status = complete` → 直接返回已有结果（幂等）；
   - 已有且 `status = landing`（上次中途失败）→ 复用同一 `bundle_id`，从 `last_committed_seq + 1` 续跑；
   - 没有 → 整包原样存为 Blob（不再压缩，§8.3），登记 `raw.bundle(status = landing, last_committed_seq = 0)`；
2. 用**随机读取**方式打开包：`LocalFsBlobStore` 直接对存储文件用 `ZipFile`；其他实现先下载到本地临时文件。读中央目录，按 §6.2 分类，数据成员按 `(archived_at, member_path)` 排序并编号 `seq = 1, 2, …`（**包内条目本身不按时间排序**，样本已确认）；
3. 跳过 `seq ≤ last_committed_seq` 的成员，其余逐个处理：解压、算 `sha256`、调 `inspector`：
   - 无效 → 登记 `bundle_member(kind = invalid)` 并计数，**不进时间线**（否则会出现 A → 空 → A 这种假变化）；
   - 有效 → 按 §4.2 落地；新版本写 `raw.file`（`location_kind = bundle_member`）和 `bundle_member`；看到 / 向前延伸只计数；冲突登记 `raw.file(conflict = true)` 并计数，**不写 `bundle_member`**（`bundle_member` 只放新版本，`forEachNewMember` 不会读到冲突内容）；存档成员不记 `raw.sighting`（§5.7）；
4. 字典成员登记为 schema 版本线索（D01 §5.1）；无法识别的成员登记并告警；
5. **每 1,000 个成员提交一批**：同一事务里写入这批的清单，把这批的计数和受影响区间**累加**进 `raw.bundle.counts`、`affected_from/to`，更新 `last_committed_seq`；
6. 最后一批的事务里把包标为 `complete`，并发**一个** `RawBundleLanded`（§7）。

- 续跑时已提交的批次不会再处理，计数不会被重放冲成 0；`bundle_member` 写入用 `ON CONFLICT DO NOTHING` 兜底；
- 包处于 `landing` 时，时间线上已经能看到它已提交的成员。这没有问题：每个成员的落地都是原子的、保持不变式，下游以 `RawBundleLanded` 为准开始处理（RV02 #2.1）；
- 每次只解压一个成员，不把整包读进内存。

### 6.2 成员分类

存档包内路径格式（样本实测，见 R01、RV01 #4）：

```
<URL 编码的原始目录>/<文件名>
```

| 顺序 | 条件 | 分类 |
|---|---|---|
| 1 | 目录条目（以 `/` 结尾） | **跳过**，不登记（早期月包里都有一个） |
| 2 | 文件名为 `YYYYMMDD-HHmm-<原文件名>`，且原文件名 = 资源 URL（或 `url_history` 中某个旧 URL）的文件名 | `data` |
| 3 | 文件名以 `data-dictionary.pdf` 结尾，前缀为 `YYYYMMDD-HHmm-` 或 `YYYY-MM-DD-` | `dictionary`（前缀上的日期即字典日期） |
| 4 | 其他 | `unknown` |

`archived_at` 由 `YYYYMMDD-HHmm` 按 **Asia/Hong_Kong** 解析（存档 API 时间均为 GMT+8）。

> 示例：2023-07 气温月包里的字典是 `2021-05-19-data-dictionary.pdf`，2026 年的日包里是 `20250312-0000-data-dictionary.pdf`。

### 6.3 为什么每个包只发一个事件

一个月包可能产生几千个新版本。逐个发 `RawFileLanded` 会让事件表和处理层的调度开销都很大；按包发一个事件，处理层用 `forEachNewMember` 顺序读完（§9），只打开一次包。

---

## 7. 事件

| 事件 | 何时发 | 消费方 |
|---|---|---|
| `RawFileLanded` | live / refetch 产生新版本；拆分产生的 v 和 p′ | process |
| `RawBundleLanded` | 一个存档包落地完成 | process |
| `RawTimelineAdjusted` | `land()` 路径（live 迟到、refetch）触发了向前延伸或拆分 | process |
| `RawFileQuarantined` | 采集内容校验不过（`stage: ingest`）；同刻冲突（`stage: timeline`） | 运维 / 告警 |

事件和清单写入在**同一事务**里，通过 Modulith 事件发布注册表保证"至少一次"（D00 §7）。

- **受影响区间** `affected_from / affected_to`：本次落地改变了有效区间的时间范围，覆盖新版本、向前延伸（`[新起点, 原起点]`）、拆分涉及的所有区间。它可能超出包的 `time_range`（例如跨午夜的向前延伸）；
- 内容里没有观测时间、要靠版本区间定时间的资源，处理层按受影响区间重读时间线（D04），而不是只看 `time_range`；
- 存档包路径只发一个 `RawBundleLanded`，包内的向前延伸和拆分不再单独发事件。

```json
{ "type": "RawFileLanded", "schema_ver": 1,
  "file_id": "…", "resource_id": "…", "variant": "en", "partition_key": null,
  "mode": "LIVE", "version_time": "2026-12-11T06:30:00Z", "sha256": "…" }

{ "type": "RawBundleLanded", "schema_ver": 1,
  "bundle_id": "…", "resource_id": "…", "variant": "en", "partition_key": null,
  "period": "M", "bundle_timestamp": "20230701",
  "new_versions": 4454, "extended": 0, "split": 0, "conflict": 0, "invalid": 0,
  "time_range":     ["2023-07-01T00:01+08:00", "2023-07-31T23:55+08:00"],
  "affected_range": ["2023-07-01T00:01+08:00", "2023-08-01T00:09+08:00"] }

{ "type": "RawTimelineAdjusted", "schema_ver": 1,
  "resource_id": "…", "variant": "en", "partition_key": null,
  "kind": "EXTENDED", "affected_range": ["2026-12-11T10:08+08:00", "2026-12-11T10:09+08:00"] }

{ "type": "RawFileQuarantined", "schema_ver": 1, "stage": "ingest",
  "quarantine_id": "…", "resource_id": "…", "reason": "CONTENT_MISMATCH", "sniffed_type": "html" }
```

`UNCHANGED`（单纯"看到"）不发事件，只在 `ops.fetch_log` 和 `raw.sighting` 留记录（D02 §11.3）。

---

## 8. 物理存储

### 8.1 `BlobStore` 接口

按 S3 语义设计，**不依赖重命名、追加、目录**：

```java
public interface BlobStore {
    void put(String key, byte[] data);                  // 单个文件；key 已存在且内容相同 → 视为成功
    void put(String key, Path source, String sha256);   // 存档包：复制本地文件，校验 sha256，不读进内存
    byte[] get(String key);
    Optional<Path> localPath(String key);               // 本地实现直接给 ZipFile 打开；对象存储实现返回空
    void copyTo(String key, Path target);               // 对象存储实现：先下载到临时文件再打开
    Optional<BlobMetadata> head(String key);
    Stream<String> list(String prefix);      // 只给维护任务用（孤儿清理、巡检）
    void delete(String key);                 // 只给隔离区过期和孤儿清理用
}
```

| 实现 | 阶段 | 说明 |
|---|---|---|
| `LocalFsBlobStore` | V1 | 根目录默认 `./data`（Docker 下为挂载卷）；先写 `.tmp/`，校验哈希后原子移动到目标路径并 fsync |
| `S3BlobStore` | 以后 | SeaweedFS / S3 共用；用 `If-None-Match: *` 防止覆盖 |

### 8.2 Key 布局

```
<root>/
├── raw/<dataset_id>/<resource_id>/<variant>/dt=YYYY-MM-DD/<HHmmss>_<sha12>.<ext>[.zst]
├── bundles/<dataset_id>/<resource_id>/period=<D|M>/<YYYYMMDD>_<sha12>.zip
├── quarantine/<dataset_id>/<resource_id>/dt=YYYY-MM-DD/<HHmmss>_<sha12>.<ext>.zst
└── .tmp/                        # 只有本地实现有
```

| 部分 | 规则 |
|---|---|
| `dt` | **HKT 日期**。分区资源且分区参数是日期 → 分区日期；其余 → `fetched_at` 的日期 |
| `<HHmmss>` | `fetched_at` 的 HKT 时间 |
| `<sha12>` | `sha256` 前 12 位（只为了好认，唯一性由清单表保证） |
| `<ext>` | 资源 `format`；隔离区用嗅探到的类型（如 `.html`） |
| `<variant>` | 语言变体；没有变体的资源填 `default` |

Key 只是给人看的位置，**程序一律通过清单表定位**，不解析 key。同一内容再次出现时引用已有 Blob，所以一个旧 `dt` 目录里的文件可能被后来的版本引用，这是正常的。

> 示例：`raw/hko.regional_weather/hko.regional_weather.temperature/en/dt=2026-12-11/143005_3f9a1c0b2e7d.csv.zst`

### 8.3 压缩

| 格式 | 处理 |
|---|---|
| csv / json / xml / geojson / txt / html | zstd（默认级别 3），扩展名加 `.zst` |
| zip / xlsx / gz / pdf / 图片 | 不压缩（已经是压缩格式） |

- `sha256` 始终按压缩前的字节计算，压缩只是存储编码；
- 读取时透明解压（§9）。

### 8.4 小文件打包（V2，预留）

覆盖式资源会持续产生大量小文件。V1 不打包；当单个资源的文件数或总文件数超过阈值时（D03-Q1），由维护任务把已经结束的某一天打包成**支持随机读取**的容器，`raw.blob.storage_key` 改为指向包内成员。因为程序只通过清单表定位，打包对其他模块透明。

---

## 9. 接口（rawstore 的 `api` 包）

```java
public interface RawStore {
    LandingResult land(LandingRequest req);              // live / refetch：NEW_CONTENT / UNCHANGED / CONFLICT
    BundleLandingResult landBundle(BundleLandingRequest req, ContentInspector inspector);
    boolean hasCompleteBundle(String resourceId, String period, String bundleTimestamp); // 补数时跳过已完成的包
    void recordSighting(VersionKey key, Instant seenAt, RawMode mode); // 304
    QuarantineResult quarantine(QuarantineRequest req);  // CONTENT_MISMATCH

    RawContent open(FileId id);                          // 解压后的原始字节流 + 元信息
    void forEachNewMember(BundleId id, Consumer<RawContent> c); // 按 (archived_at, member_path) 顺序读包里的新版本
    List<RawFileView> versions(VersionKey key, Instant from, Instant to); // 时间线查询（不含 redundant / conflict）
}

public interface ContentInspector {                      // 由调用方（ingest）实现
    Inspection inspect(byte[] content);                  // → { changeHash, valid, reason }
}
```

- `LandingRequest` 字段就是 D02 §11.1 的输出约定，其中 `change_hash` 由采集层算好；**原始层不读 `hash_scope`**；
- `BundleLandingRequest` 除下载信息外，带 `expectedFilenames`（当前 URL 和 `url_history` 的文件名），用于 §6.2 成员分类；
- `ContentInspector` 由采集层按资源配置（`hash_scope`、`min_records`）实现，原始层只调用；依赖方向始终是 ingest → rawstore；
- `forEachNewMember` 和 `landBundle` 一样要求随机读取（非本地实现先下载到临时文件）；
- `open` 边读边算哈希，读完和 `sha256` 不一致时抛出完整性异常；
- 处理层只通过这个接口读原始内容，不直接访问存储或 `raw.*` 表。

---

## 10. 一致性与故障

| 情况 | 处理 |
|---|---|
| 写入顺序 | ① 写对象（本地：临时文件 → 校验 → 原子移动）② 一个数据库事务写清单 + 事件。先有字节、后有记录 |
| ① 成功、② 失败 | 留下孤儿对象。每周孤儿清理：存储里有、清单里没有、且超过 24 小时的对象删除 |
| 重试 / 重放 | 版本键加锁 + §4.1 规则，同一内容不会产生重复版本；同 `sha256` 的 Blob 直接复用 |
| 清单里有、存储里没有 | 完整性巡检发现后告警；能从源站或存档重新拿到的重新落地，拿不到的记为数据丢失 |
| 字节损坏 | 读取时校验（§9）+ 定期抽样巡检（默认每天 1%） |
| 不变式 I1 / I2 被破坏（§4.1） | 巡检发现后告警；相邻同内容的把后者标 `redundant` 并合并区间 |
| 存档包长时间停在 `landing` | 下次补齐时续跑（§6.1）；超过 24 小时告警 |
| 备份 | 清单表随数据库备份；对象存储的备份方式在 D09 定（D03-Q4） |

---

## 11. 隔离区

- 采集时 `CONTENT_MISMATCH`（D02 §6.1）的正文存入 `quarantine/`，登记 `raw.quarantine`：资源、原因、嗅探类型、抓取元信息、`storage_key`；
- 隔离的内容**不进入版本时间线**，不发 `RawFileLanded`；
- 保留 180 天，过期删除（D03-Q3）；
- 处理层解析失败的文件**不进这里**：文件仍是正常版本，失败原因记在处理层自己的表里（D04）。

---

## 12. 保留与容量

| 区域 | 保留 | 理由 |
|---|---|---|
| `raw/` | 永久 | 所有下游都可以从这里重跑（D00 P2） |
| `bundles/` | 永久 | 补数重跑的来源；源站存档也可能下线 |
| `quarantine/` | 180 天 | 只用于排查 |
| `.tmp/`、孤儿对象 | 24 小时 | — |

上云后，用对象存储的生命周期规则**按对象年龄**把旧对象转到低频存储，不需要改 key。

**容量估算方法**（各数据集档案里写具体数字）：

```
每年体积 ≈ 新版本数 / 年 × 单个版本大小 × 压缩率  +  存档包体积
```

- 覆盖式资源：新版本数 ≈ 数据更新次数（"看到"不占空间）；
- 累积全量资源：**每个版本都是一份完整文件**，体积随历史增长，是最大的消耗项（D03-Q2）；
- 存档包：按原样保存，体积见各数据集档案的补数估算。

---

## 13. 可观测性

| 指标 | 维度 | 用途 |
|---|---|---|
| 新版本数 / "看到"数 / 向前延伸数 | 资源 | 与轮询频率对照；向前延伸数 ≈ live 已拿到、存档里又出现的版本 |
| 拆分数、冲突数、`redundant` 数 | 资源 | 正常应接近 0；持续出现说明时间线有问题 |
| 存储字节数、压缩率 | 资源、区域 | 容量 |
| 存档包统计（新版本率、无效 / 无法识别成员数） | 资源 | 包格式是否变化 |
| 孤儿对象数、巡检失败数 | — | 一致性 |
| 隔离数 | 资源、原因 | 源站返回异常内容 |

**告警**：巡检发现哈希不一致、对象缺失或相邻同内容版本；存档包出现 `unknown` 成员；隔离数、拆分数突增。

---

## 14. 模块内部结构（草案）

```
rawstore/
├── api/            RawStore、ContentInspector、LandingRequest、BundleLandingRequest、RawContent、VersionKey、事件类型
└── internal/
    ├── blob/         BlobStore 接口、LocalFsBlobStore
    ├── layout/       key 生成（§8.2）
    ├── codec/        按格式选择压缩、zstd 编解码
    ├── timeline/     版本时间线：同刻冲突 / 看到 / 拆分 / 向前延伸（§4）、raw.sighting
    ├── bundle/       解包（ZipFile 随机读取）、成员分类、断点续跑（§6）
    ├── manifest/     raw.* 表访问
    └── maintenance/  孤儿清理、完整性巡检、隔离区过期
```

应用配置（不属于数据集配置）：

```yaml
citypulse:
  rawstore:
    backend: local-fs
    local-fs:
      root: ./data
    compression: { codec: zstd, level: 3 }
    quarantine-retention: 180d
    orphan-sweep: { grace: 24h, cron: "0 0 3 * * SUN" }
    scrub: { cron: "0 30 3 * * *", sample-ratio: 0.01 }
```

zstd 的 Java 实现用 `zstd-jni`（D09 §4）。

---

## 15. 对其他文档的影响

| 文档 | 修改 |
|---|---|
| D00 §5.2 | 路径约定、清单表、压缩改为引用本文；schema 指纹和处理状态改归处理层 |
| D00 §7.3 | 新增 `RawBundleLanded`；`RawFileQuarantined` 加 `stage` |
| D02 §0 / §3 / §6.1 | 新版本判断改由原始层给出 |
| D02 §9.3 / §11 / §13 | 解包登记移到原始层；存档包落地发 `RawBundleLanded` |
| `.gitignore` | 忽略 `data/`（本地 BlobStore 根目录） |

---

## 16. 待定

| 编号 | 问题 | 建议 |
|---|---|---|
| D03-Q1 | 小文件打包的触发阈值和容器格式 | V1 不做；单资源文件数超过约 100 万再评估 |
| D03-Q2 | 累积全量资源是否改为增量存储 | V1 每版全量（简单、可重跑）；体积成为问题再评估 |
| D03-Q3 | 隔离区保留期 | 180 天（默认） |
| D03-Q4 | 对象存储备份 | D09 定 |
| D03-Q5 | `raw.sighting` 长期体积 | V1 不处理；以后把 90 天前的记录按天压缩成区间 |

---

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 初稿 |
| v0.2 | 2026-12-11 | §14 zstd 实现定稿（D09 §4） |
| v0.3 | 2026-12-14 | RV01：§4 重写时间线规则（新增向前延伸、拆分、不变式、排序与锁）；§5 新增 `raw.sighting`、`start_uncertain`、`invalid` 成员；§6 改为 ZipFile 随机读取、跳过目录条目、兼容两种字典文件名、无效成员不进时间线；`change_hash` 改由调用方计算（`ContentInspector`）；§7、§8.2、§9、§10、§13 同步 |
| v0.4 | 2026-12-14 | RV02：§4 新增规则 0（同刻冲突）、不变式 I2 与唯一约束、不变式论证；拆分改按版本键查确认、c₋/c₊ 严格不等、p′ 元信息与 `derived_from`；§5 `raw.sighting` 改键、新增 `conflict`、`raw.bundle.status` / `last_committed_seq` / 受影响区间；§6.1 断点续跑与按批累加、`expectedFilenames`；§7 事件补 `variant` / `partition_key` / `affected_range`，新增 `RawTimelineAdjusted`；§9 / §10 / §13 / §14 同步 |
| v0.5 | 2026-12-14 | 第 3a 步代码落地：§5 表结构以 V2__raw.sql 为准；§9 接口 V1 差异——内容用 `byte[]`、`recordSighting` 带 mode、`landBundle` / `forEachNewMember` 在 3c 加入；`land()` 只接受 live / refetch |
| v0.6 | 2026-12-15 | 第 3c 步代码落地（P01 §4.4、4.10、4.11）：§5.3 计数拆成 9 列，表结构以 V4__bundle.sql 为准；§6.1 冲突成员不写 `bundle_member`、存档成员不记 sighting；§8.1 `BlobStore` 单文件用 `byte[]`、存档包用文件路径（`put(key, Path)`、`localPath`、`copyTo`），`head` / `list` 留给维护任务时再加；§9 加 `hasCompleteBundle`。`BundleLandingRequest` 带本地文件路径，`ContentInspector` 由 ingest 实现 |
