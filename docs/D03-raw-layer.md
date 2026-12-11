# D03 原始层设计

| 项目 | 内容 |
|---|---|
| 文档编号 | D03 |
| 版本 | v0.2（初稿） |
| 日期 | 2026-12-11 |
| 上游文档 | D00 总体架构（ADR-004）、D02 采集层 |
| 下游文档 | D04 处理层、D05 数据模型、D09 部署与运维 |
| 状态 | 初稿，待评审 |

> 本文只写通用规则（D00 §0.1）。出现的具体数据集只作示例，标为"示例"。

---

## 0. 范围与边界

**原始层（rawstore 模块）负责**：把采集层交来的内容**原样、可验证、可追溯**地保存下来，并维护每个资源的**版本时间线**。

| 做 | 不做 |
|---|---|
| 计算内容哈希，判断是新版本还是"又看到一次"（§4） | 发 HTTP 请求（采集层） |
| 压缩、存储、读取原始字节（§8、§9） | 解析业务字段、计算 schema 指纹（处理层 D04） |
| 解开存档包、登记包内成员（§6） | 记录解析成功 / 失败（处理层 D04 自己的表） |
| 隔离内容校验不过的正文（§11） | 判断数值是否合理 |
| 发出落地事件（§7） | 写 Staging / Core |

**输入**：采集层调用 `RawStore` 接口（§9）。
**输出**：对象存储里的文件 + `raw.*` 清单表 + 事件。

> 与 D02 v0.5 的分工调整：原来"哈希相同就丢弃"由采集层判断，现在**由原始层判断**，因为版本时间线只在原始层；存档包的解包登记也从采集层移到原始层。D02 已同步（v0.6）。

---

## 1. 设计原则

| # | 原则 | 说明 |
|---|---|---|
| R1 | 原样保存 | 存的是源站返回的原始字节（压缩只是可逆编码），不做任何清洗 |
| R2 | 只追加 | 清单表只有两个字段可以更新：`last_seen_at` 和 `redundant`（§5.5）；其余写入后不再修改 |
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
| **版本键** | `(resource_id, variant, partition_key)`：版本时间线按它分开维护。非分区资源的 `partition_key` 为空 |
| **版本时间** `version_time` | 存档模式取 `archived_at`（包内文件名上的时间），其余取 `fetched_at` |
| **看到（sighting）** | 再次拿到与当前版本相同的内容（或 304），只更新该版本的 `last_seen_at` |
| **存档包（Bundle）** | data.gov.hk 存档 API 返回的日包 / 月包，整包作为一份 Blob 保存 |
| **包内成员** | 存档包里的一个文件；**不单独存储**，通过"包 + 成员路径"读取 |

一个版本的**有效区间**是 `[version_time, 下一个版本的 version_time)`；`last_seen_at` 是这个区间里最后一次被确认的时间。两者之间的空白就是"不确定期"，处理快照型数据时有用（D04）。

---

## 3. 标识与哈希

| 标识 | 计算方式 | 用途 |
|---|---|---|
| `sha256` | 原始字节（**压缩前**）的 SHA-256 | 物理去重、完整性校验、溯源 |
| `change_hash` | 资源配了 `hash_scope` 时，按其规则取出的部分再取 SHA-256；否则等于 `sha256`（D02 §3.2） | 判断是不是新版本 |
| `file_id` | UUIDv7（按时间有序） | 版本主键，事件和 Core 层的 `source_file_id` 引用它 |
| `bundle_id` | UUIDv7 | 存档包主键 |

`change_hash` 相同而 `sha256` 不同时（例如只有服务端生成时间变了），按"看到"处理，正文丢弃。

---

## 4. 版本时间线与去重

### 4.1 落地规则

新内容 x（版本键 K、版本时间 t、`change_hash` h）落地时，在 K 的时间线上：

1. 找 t 之前（含 t）最近的版本 p；
2. **p 存在且 `p.change_hash == h`** → 这是一次"看到"：`p.last_seen_at = max(p.last_seen_at, t)`，结果 `UNCHANGED`，正文丢弃；
3. **否则** → 新建版本 v，结果 `NEW_CONTENT`：
   - 如果这份字节在本资源里已经存过（同 `sha256` 的 Blob 已存在），v 直接引用它，不再写一份；
   - 找 t 之后最近的版本 n：如果 `n.change_hash == h`，说明 n 其实只是 v 的"又看到"，把 n 标为 `redundant`，并把 `v.last_seen_at` 推到 `n.last_seen_at`。n 已经发出的事件不撤回，处理层按幂等处理（D04）。

同一 K 上的落地**串行执行**：事务里先取 `pg_advisory_xact_lock(hash(K))`，再做上面的比较和写入。

### 4.2 为什么不只和"上一次"比

日常采集按时间顺序到达，只和最新版本比就够了。但**存档补数会把历史内容插进时间线中间**，所以规则按版本时间找前后邻居，而不是按写入顺序。

> 示例：某覆盖式资源 live 在 10:00 拿到 A、10:20 拿到 C；当晚补齐时存档里有 10:10 的 B。B 落地时前邻居是 A（不同）→ 新版本；后邻居是 C（不同）→ 不动。若存档里 10:10 是 C，则 C(10:20) 被标为 `redundant`，C(10:10) 成为版本起点。

### 4.3 304 与"看到"

采集层收到 304 时没有正文，调用 `recordSighting(K, seenAt)`，更新 K 当前最新版本的 `last_seen_at`。

### 4.4 物理去重的范围

物理去重限定在**同一资源内**（键是 `(resource_id, sha256)`）。不同资源碰巧内容相同时各存一份：这种情况很少，换来的是每份 Blob 只属于一个资源，归属和删除都简单。

---

## 5. 清单表（概念级）

字段类型、索引细节在 D05 定稿。所有表在 `raw` schema 下，**只有 rawstore 写**（D00 §6.1）。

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
| `resource_id`、`variant`、`partition_key` | 版本键 |
| `version_time` | §2 |
| `sha256`、`change_hash` | §3 |
| `location_kind` | `blob` / `bundle_member` |
| `blob_id` 或 `bundle_id` + `member_path` | 二选一 |
| `mode` | live / refetch / archive |
| `fetched_at`、`archived_at`、`published_at` | 三种时间（D00 §4.3）；`published_at` 取 Last-Modified，没有为空 |
| `request_url`、`final_url`、`http_status`、`headers` | 抓取元信息（D02 §11.1）；包内成员取包的 |
| `bom`、`sniffed_type` | 轻量校验结果 |
| `first_seen_at` / `last_seen_at` | 首次 / 最后一次确认 |
| `redundant` | §4.1 |
| `config_revision` | 落地时生效的配置版本（D00 §13.1） |

### 5.3 `raw.bundle` 存档包

| 字段 | 说明 |
|---|---|
| `bundle_id` | 主键 |
| `resource_id`、`sha256` | 唯一键（同一个包重复下载只登记一次） |
| `period`、`bundle_timestamp` | `D` / `M`，以及包的时间戳 |
| `blob_id` | 整包的 Blob |
| `fetched_at`、`request_url` | 下载信息 |
| `counts` | 成员统计：数据文件数、新版本数、"看到"数、字典数、无法识别数 |
| `time_range` | 包内数据成员的 `archived_at` 范围 |

### 5.4 `raw.bundle_member` 包内成员

**只登记有意义的成员**：产生了新版本的数据文件、字典文件、无法识别的文件。只算"看到"的重复成员不逐条登记，计入 `raw.bundle.counts`。

> 示例：`hko.regional_weather` 2023-07 气温月包有 22,341 个文件、4,454 个不同内容，只登记约 4,455 条（含字典），而不是 2.2 万条。

| 字段 | 说明 |
|---|---|
| `bundle_id`、`member_path` | 主键 |
| `kind` | `data` / `dictionary` / `unknown` |
| `archived_at` | 从文件名解析（§6.2） |
| `sha256`、`size` | 成员内容 |
| `file_id` | `kind=data` 时指向它产生的版本 |

### 5.5 可变字段

只有 `raw.file.last_seen_at` 和 `raw.file.redundant` 会在写入后更新，其他字段一律不改（R2）。修正错误数据的方式是新增记录，而不是改旧记录。

### 5.6 `raw.quarantine` 隔离记录

见 §11。

---

## 6. 存档包

### 6.1 落地步骤

采集层下载整包后调用 `landBundle`（§9），原始层：

1. 计算整包 `sha256`；同一资源已有同哈希的包 → 直接返回已有结果（幂等）；
2. 整包原样存为 Blob（不再压缩，§8.3），登记 `raw.bundle`；
3. 顺序遍历包内条目，按 §6.2 分类；
4. 数据成员按 `archived_at` 排序，逐个计算 `sha256` / `change_hash`，套用 §4.1；新版本写 `raw.file`（`location_kind = bundle_member`）；
5. 字典成员登记为 schema 版本线索（D01 §5.1）；无法识别的成员登记并告警；
6. 写 `raw.bundle.counts`、`time_range`，发**一个** `RawBundleLanded` 事件（§7）。

步骤 2～6 的数据库写入在一个事务里完成；遍历是流式的，不把整包读进内存。

### 6.2 成员路径解析

存档包内路径格式（样本实测，见 R01）：

```
<URL 编码的原始目录>/<YYYYMMDD-HHmm>-<原文件名>
```

| 条件 | 分类 |
|---|---|
| 原文件名 = 资源 URL 的文件名（或 `url_history` 中某个旧 URL 的文件名），且目录能对上 | `data` |
| 原文件名以 `data-dictionary.pdf` 结尾 | `dictionary`（文件名上的日期即字典日期） |
| 其他 | `unknown` |

`archived_at` 由 `YYYYMMDD-HHmm` 按 **Asia/Hong_Kong** 解析（存档 API 时间均为 GMT+8）。

### 6.3 为什么每个包只发一个事件

一个月包可能产生几千个新版本。逐个发 `RawFileLanded` 会让事件表和处理层的调度开销都很大；按包发一个事件，处理层用 `forEachNewMember` 顺序读完（§9），只打开一次包。

---

## 7. 事件

| 事件 | 何时发 | 消费方 |
|---|---|---|
| `RawFileLanded` | live / refetch 产生新版本 | process |
| `RawBundleLanded` | 一个存档包落地完成 | process |
| `RawFileQuarantined` | 内容校验不过、正文进隔离区（`stage: ingest`） | 运维 / 告警 |

事件和清单写入在**同一事务**里，通过 Modulith 事件发布注册表保证"至少一次"（D00 §7）。

```json
{ "type": "RawFileLanded", "schema_ver": 1,
  "file_id": "…", "resource_id": "…", "variant": "en", "partition_key": null,
  "mode": "LIVE", "version_time": "2026-12-11T06:30:00Z", "sha256": "…" }

{ "type": "RawBundleLanded", "schema_ver": 1,
  "bundle_id": "…", "resource_id": "…", "period": "M", "bundle_timestamp": "20230701",
  "new_versions": 4454, "time_range": ["2023-07-01T00:01+08:00", "2023-07-31T23:55+08:00"] }

{ "type": "RawFileQuarantined", "schema_ver": 1, "stage": "ingest",
  "quarantine_id": "…", "resource_id": "…", "reason": "CONTENT_MISMATCH", "sniffed_type": "html" }
```

`"UNCHANGED"` 不发事件，只在 `ops.fetch_log` 留记录（D02 §11.3）。

---

## 8. 物理存储

### 8.1 `BlobStore` 接口

按 S3 语义设计，**不依赖重命名、追加、目录**：

```java
public interface BlobStore {
    void put(String key, InputStream data, long size, BlobMetadata meta); // key 已存在且内容相同 → 视为成功
    InputStream get(String key);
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
    LandingResult land(LandingRequest req);              // live / refetch：返回 NEW_CONTENT 或 UNCHANGED
    BundleLandingResult landBundle(BundleLandingRequest req);
    void recordSighting(VersionKey key, Instant seenAt); // 304
    QuarantineResult quarantine(QuarantineRequest req);  // CONTENT_MISMATCH

    RawContent open(FileId id);                          // 解压后的原始字节流 + 元信息
    void forEachNewMember(BundleId id, Consumer<RawContent> c); // 按 archived_at 顺序读包里的新版本
    List<RawFileView> versions(VersionKey key, Instant from, Instant to); // 时间线查询（含 redundant 标记）
}
```

- `LandingRequest` 字段就是 D02 §11.1 的输出约定，加上资源的 `hash_scope`（由 catalog 提供）；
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
| 新版本数 / "看到"数 | 资源 | 与轮询频率对照 |
| `redundant` 数 | 资源 | 补数与 live 的重叠程度 |
| 存储字节数、压缩率 | 资源、区域 | 容量 |
| 存档包统计（新版本率、无法识别成员数） | 资源 | 包格式是否变化 |
| 孤儿对象数、巡检失败数 | — | 一致性 |
| 隔离数 | 资源、原因 | 源站返回异常内容 |

**告警**：巡检发现哈希不一致或对象缺失；存档包出现 `unknown` 成员；隔离数突增。

---

## 14. 模块内部结构（草案）

```
rawstore/
├── api/            RawStore、RawContent、VersionKey、事件类型
└── internal/
    ├── blob/         BlobStore 接口、LocalFsBlobStore
    ├── layout/       key 生成（§8.2）
    ├── codec/        按格式选择压缩、zstd 编解码
    ├── timeline/     版本时间线与去重（§4）
    ├── bundle/       解包、成员路径解析（§6）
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

---

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 初稿 |
| v0.2 | 2026-12-11 | §14 zstd 实现定稿（D09 §4） |
