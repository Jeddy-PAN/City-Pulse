# 香港城市脉搏（City Pulse）总体架构设计

| 项目 | 内容 |
|---|---|
| 文档编号 | D00 |
| 版本 | v0.12（草案） |
| 日期 | 2026-12-11 |
| 作者 | Chengjie Pan |
| 状态 | 框架已定，各层细节见后续分册 |

---

## 0. 文档体系

本文档只确定**总体框架**：分层、边界、核心概念、技术选型和已定决策。各层的具体设计写在分册里，等确定具体数据集后再逐层细化。

| 编号 | 文档 | 内容 | 状态 |
|---|---|---|---|
| D00 | 总体架构设计（本文） | 框架、边界、选型、决策 | 草案 v0.13 |
| R01 | 首批样本调研结论 | 样本观察，作为 D01 / D02 的输入 | 完成 |
| RV01 | 设计评审意见整理 `docs/reviews/` | 外部评审的逐条核对与处理 | 已处理 |
| RV02 | 复审意见整理 `docs/reviews/` | RV01 修改后的复审 | 已处理 |
| P01 | 第 3 步实施计划 `docs/plans/` | 采集层 + 原始层的拆分、表、测试、验收 | 完成 |
| P02 | 第 4 步实施计划 `docs/plans/` | 天气垂直切片（core + process + query） | 完成 |
| RV03 | P01 评审意见整理 `docs/reviews/` | P01 v0.2 + 3a 代码 | 已处理 |
| DS | 数据集档案 `docs/datasets/` | 每个数据集一份，索引见 README | 4 份 |
| — | 参考数据档案 `docs/reference/` | 源站、口岸、气象站 | 3 份 |
| D01 | 数据集注册表与映射配置 | catalog 模型、映射配置规范、数据字典转换 | 初稿 v0.9 |
| D02 | 采集层设计 | Connector、增量判断、补数、重试 | 初稿 v0.11 |
| D03 | 原始层设计 | 存储约定、raw_file 清单、压缩与归档 | 初稿 v0.6 |
| D04 | 处理层设计 | 解码器、映射配置、校验、状态表、事务隔离 | 初稿 v0.1 |
| D05 | 统一数据模型与存储设计 | Core 维度表、TimescaleDB 超表、并发与幂等约定 | 初稿 v0.1 |
| D06 | 事件与调度设计 | 事件清单、outbox、调度、补数任务 | 待写 |
| D07 | 衍生分析设计（Python worker） | 基线、异常、关联算法 | 待写 |
| D08 | 服务层（Query API）设计 | `/api/v1` 目录与时序查询规范 | 初稿 v0.1 |
| D09 | 部署与运维 | 环境、监控、CI/CD | 部分 v0.1（代码骨架、依赖、本地环境） |

### 0.1 文档分层约定（2026-12-11 定）

文档分成五类。**通用设计文档只写框架和规则，不写某个数据集的具体情况。**

| 类别 | 位置 | 内容 | 什么时候改 |
|---|---|---|---|
| 通用设计 D00～D09 | `docs/` | 框架、抽象、规则、选型、ADR | 只有出现**新的通用能力**时才改：新的数据形态、发布方式、接入方式、Connector、结果类型 |
| 数据集档案 DS | `docs/datasets/<dataset_id>.md` | 单个数据集的调研结论、四个分类维度、采集计划及理由、特殊情况、覆盖范围、待定问题 | 接入或调整该数据集时 |
| 参考数据档案 | `docs/reference/<name>.md` | 跨数据集共用的实体（口岸、气象站、源站特性等）及其别名规则 | 参考实体变化时 |
| 配置 | `datasets/**.yaml` | 机器读取的注册、映射、参考数据（ADR-005，**以此为准**） | 和对应档案同步修改 |
| 调研记录 R | `docs/R0x-*.md` | 某一次调研的原始结论 | **不回写**，只按时间存档 |
| 实施计划 P | `docs/plans/Pxx-*.md` | 某一步编码的拆分、文件、测试、验收；与设计的差异 | 实施过程中更新，完成后存档 |
| 评审记录 RV | `docs/reviews/RVxx-*.md` | 评审意见的核对与处理结论；评审原文放 `docs/reviews/raw/` | **不回写**，处理结果体现在各文档的修订记录 |

规则：
1. 通用文档里可以用具体数据集举例，但必须标成 `> 示例（见 DS-xxx）`，**不写只适用于某个数据集的规则或数值**。
2. **接入新数据集 = 新增一份 DS 档案 + YAML 配置**。能用现有分类和 Connector 描述的，不改通用文档。
3. 接入时发现现有分类装不下（例如需要新的发布方式），先改通用文档、记修订，再写 DS 档案。
4. DS 档案统一模板：基本信息 → 资源清单 → 分类（形态 / 发布 / 接入 / 补数）→ 样本观察 → 采集计划及理由 → 映射要点 → 覆盖范围 → 特殊情况 → 待定问题 → 修订记录。

### 0.2 待迁移内容

D01、D02 初稿写在这条约定之前，混入了首批数据集的内容。✅ **已于 2026-12-11 完成迁移**（D01 v0.6、D02 v0.5），下表保留作为记录。

> 和原计划的一处差别：`datasets/**.yaml` 还没有创建，配置草案暂时写在各档案的"配置草案"一节；YAML 文件在第一段代码时随 JSON Schema 一起落地（D01-Q5）。

| 原位置 | 内容 | 迁到 | 原位置保留 |
|---|---|---|---|
| D01 §1 | 首批数据集清单 | `docs/datasets/README.md`（数据集索引） | 删除 |
| D01 §3.1 | 首批资源的分类表 | 各 DS 档案 | 一行示例 |
| D01 §7.1 | 具体源站及限速数值 | `datasets/sources.yaml` + `docs/reference/sources.md` | 字段说明 |
| D01 §7.2～7.5 | 各数据集的配置示例 | 各 DS 档案 + `datasets/<id>/dataset.yaml` | 一份通用骨架示例 |
| D01 §8.1 / §8.2 | 口岸别名、气象站 | `docs/reference/control_points.md`、`weather_stations.md` | "参考数据 + 带生效期的别名"通用规则 |
| D01 §10 | Q1、Q2、Q4 | 对应 DS / 参考数据档案 | 只留通用问题 |
| D02 §3.1 | 各源站是否支持 ETag / Last-Modified | `docs/reference/sources.md` | 通用策略 |
| D02 §5.2 | 首批采集计划 | 各 DS 档案 | 删除 |
| D02 §5.3 | 航班分区与定稿 | 数值进 DS-航班 | 改写为"partitioned 资源的分区重抓与定稿"通用规则 |
| D02 §8.2 | Zscaler 代理 | D09 部署与运维（属于环境，不属于数据集） | 一句引用 |
| D02 §9.5 | 补数量估算 | 各 DS 档案 | 删除 |
| D02 §12 | 告警阈值中的具体数值 | 各 DS 档案 | 通用规则（预期周期的 3 倍） |
| D02 §14 | Q1、Q3 | 对应 DS 档案 | 只留通用问题 |

R01 保持原样，作为首批调研的存档。

---

## 1. 背景与目标

### 1.1 项目定位

- **起点**：个人学习项目和作品集。
- **终点**：可以部署、可以扩展的工程项目。
- **要求**：V1 要轻，能一个人维护；架构边界从一开始就清楚，以后演进时不用推倒重来。

### 1.2 目标

把 DATA.GOV.HK 上分散的公开数据汇聚起来，统一到**同一套时间轴和空间单位**上，支持三类用途：

1. **数据可视化**：展示单个指标的变化。
2. **数据交集**：多个数据集叠加对比，计算关联。
3. **城市脉搏**：观察城市节奏，发现异常。

### 1.3 目标用户

数据记者 / 媒体、研究者 / 学生、商业分析师。

### 1.4 V1 不做的事

- 不做真正的流式处理（V1 只做定时拉取 + 批处理）。
- 不接收上游主动推送（只预留接口）。
- 不做多租户和用户体系。
- 本文档不涉及具体选哪些数据集。

---

## 2. 设计原则

| # | 原则 | 说明 |
|---|---|---|
| P1 | 接入新数据集靠配置，不改代码 | 每个数据集用一份映射配置描述；遇到特殊格式，才补一个解码器插件 |
| P2 | 原始数据只追加、不修改 | 抓回来的文件原样保存，下游可以随时重跑 |
| P3 | 幂等、可回放 | 同一个时间窗口跑多少次，结果都一样；补数和增量走同一套代码 |
| P4 | 实时和历史走同一条链路 | 实时抓取和存档补数输出同样的原始层格式 |
| P5 | 层与层之间只靠约定衔接 | 存储、调度、消息中间件可以替换，接口不变 |
| P6 | 全链路可溯源 | 每条分析结果都能追溯到原始文件 |
| P7 | 时间语义分开记录 | 观测时间、发布时间、抓取时间互不混用 |
| P8 | 先单体，后拆分 | 模块边界由代码强制约束，等边界稳定后再沿边界拆服务 |

---

## 3. 总体架构

### 3.1 逻辑分层

```
            ┌──────────────── 数据集注册表（catalog：元数据 + 映射配置） ────────────────┐
            │                                                                          │
 [0 发现] → [1 采集] → [2 原始层] → [3 处理层：解码→映射→校验→对齐] → [4 衍生] → [5 服务]
  CKAN       Connectors    对象存储         Staging / Core                Mart        Query API
  元数据     live/archive  + raw_file 清单                                 (Python)     → 前端
             push*

 横切：调度 · 事件（Outbox）· 日志/监控 · 数据血缘 · 数据库迁移（Flyway）
 * push 为后期能力
```

### 3.2 数据分层

| 数据层 | 内容 | 形式 | 写入方 |
|---|---|---|---|
| **Raw** | 原始文件，保持原样 | 对象存储 + `raw_file` 清单表 | ingest / rawstore |
| **Staging** | 按数据集解析后的结构化明细，字段完整保留 | 按领域建宽表 | process |
| **Core** | 统一数据模型：数值型时间序列 + 维度表 | `observation` 长表 + `dim_*` | process |
| **Mart** | 衍生分析结果：聚合、基线、异常、关联 | 分析结果表 / 物化视图 | analytics-worker |

### 3.3 各层职责一览

| 层 | 输入 | 输出 | 核心职责 | 分册 |
|---|---|---|---|---|
| 发现 | CKAN 接口 | 数据集元数据、配置草稿 | 资源地址、格式、更新频率 | D01 |
| 采集 | 资源地址 / 存档 API / 压缩包 | 原始字节 + 抓取元信息 | 下载、增量判断、补数、重试 | D02 |
| 原始层 | 采集输出 | 对象 + 清单记录 | 标识、去重、压缩、归档 | D03 |
| 处理层 | 原始文件 | Staging / Core 记录 | 解码、映射、校验、对齐 | D04 |
| 存储 | — | — | 表结构、分区、访问方式 | D05 |
| 衍生 | Core | Mart | 基线、异常、关联 | D07 |
| 服务 | Core / Mart | API 响应 | 查询、多指标对齐 | D08 |

---

## 4. 核心概念

### 4.1 数据集注册表（catalog）

整个平台的"控制面"。每个数据集登记以下信息：

- 来源：资源地址、格式、编码、接入方式。
- 数据形态（见 4.2）。
- 调度方式：实时轮询频率、是否需要存档补数。
- 映射配置：字段 → 统一模型的映射、类型、单位、码表、时区。
- 质量规则：取值范围、完整度、数据是否按时更新。
- schema 版本：列名指纹 → 映射配置版本。

> 映射配置以 YAML 存放在仓库 `datasets/` 目录，启动时同步进 catalog 表（ADR-005，详见 D01 §6）。

### 4.2 数据形态

按数据的**形态**分类，而不是按数据集分类。每种形态写一套通用处理逻辑：

| 形态 | 特征 | 通用处理 |
|---|---|---|
| **快照型** snapshot | 只发布"当前状态" | 按快照时间转成时间序列；历史部分用存档补 |
| **事件型** event | 源数据本身就是起止记录 | 按起止时间入事件表；"从快照推导事件"是处理层算子（D04），不属于形态 |
| **统计型** statistic | 定期发布的汇总表 | 按统计周期入库；需要处理数据修订 |
| **参考型** reference | 很少变化的维度数据 | 做成维度表，记录版本变更 |
| **明细型** record | 一条条独立的业务记录（如航班） | 按日期分区存明细，再汇总成指标 |

> 明细型为 v0.2 新增（R01）。形态只描述源数据本身（RV01 #1.4）；数据形态之外，资源还按发布方式、接入方式、可补数性分类，见 D01 §3。

### 4.3 三种时间

| 时间 | 含义 | 来源 |
|---|---|---|
| 观测时间 `observed_at` | 数据描述的是哪个时刻 | 数据内容 |
| 发布时间 `published_at` | 来源方什么时候更新 | HTTP 头 / 元数据 / 数据内容 |
| 抓取时间 `fetched_at`（存档补数时还有 `archived_at`） | 平台什么时候拿到 | 采集层 |

统一时区为 **Asia/Hong_Kong（HKT）**，存储时使用带时区的时间类型。

### 4.4 统一数据模型（概念级）

**Core 层**核心是一张数值型时间序列长表，任意两个指标都能直接对齐：

```
observation(metric_id, entity_id, ts, grain, value, attrs, source_file_id)
主键：(metric_id, entity_id, ts, grain)   —— 写入采用 upsert，保证幂等
```

配套的维度表：

| 维度表 | 内容 |
|---|---|
| `dim_metric` | 指标、单位、口径、来源数据集 |
| `dim_entity` | 观测对象、坐标、所属区 |
| `dim_calendar` | 节假日、周末、学校假期 |
| `dim_event` | 台风、暴雨等城市事件 |

> 字段细节、分区、数据修订的处理见 D05。

### 4.5 溯源

```
Mart 结果 (run_id, algo_version)
   └→ observation (source_file_id)
         └→ raw_file (sha256, source_url, fetched_at)
               └→ 对象存储中的原始文件
```

---

## 5. 各层概要

> 本节只定方向，细节在各分册里。

### 5.1 采集层（D02）

- 统一抽象成 `SourceConnector`，每种接入方式一个实现：

| Connector | 用途 |
|---|---|
| `CkanMetaConnector` | 拉取数据集元数据 |
| `HttpFileConnector` | 固定 URL（包括查询参数固定的动态接口），用条件请求 + 内容哈希判断是否变化 |
| `ParamApiConnector` | 带参数的 API（URL 模板 + 参数展开，例如按日期） |
| `ArchiveConnector` | 调用历史存档 API：查版本、下载日包 / 月包并解包（存档的 zip 包由它处理，不再单设 Connector） |
| `PushReceiver`（后期） | 接收上游推送（Webhook / MQ） |

- 所有 Connector 统一输出 **原始字节 + 抓取元信息**，下游不需要知道数据怎么来的。
- 落地后发出 `RawFileLanded` 事件。
- 以后接推送时引入 MQ（首选 Kafka / Redpanda），消息里只放文件指针，文件本身先进对象存储（claim-check）。

### 5.2 原始层（D03）

- **标识**：SHA-256 内容哈希，用于去重、溯源、判断是否变化。内容没变时只记"在 t 时刻又看到一次"。
- **路径约定**：`raw/<dataset_id>/<resource_id>/<variant>/dt=YYYY-MM-DD/<HHmmss>_<sha12>.<ext>[.zst]`，存档包单独放 `bundles/`（D03 §8.2）
- **清单表**：`raw.blob`（物理对象）、`raw.file`（版本）、`raw.bundle` / `raw.bundle_member`（存档包），见 D03 §5；schema 指纹和处理状态归处理层（D04）。
- **压缩**：文本类用 zstd；已经是压缩格式的（zip/xlsx）原样保存；小文件打包为 V2 预留项（D03 §8.4）。
- **保留**：原则上永久保留，冷数据降低存储等级。

### 5.3 处理层（D04）

两个互相独立的维度组合：

```
原始文件 → [格式解码器] → 通用记录流 → [数据集映射] → 标准化记录 → [校验] → [对齐] → Staging / Core
           按文件格式                    按映射配置/数据字典
```

- **格式解码器**：csv / xlsx / json / xml / zip / geojson，xlsx 的表头、sheet、跳过行等都由配置控制。
- **数据集映射**：数据字典（多为 PDF）由人工转成映射配置，每个数据集做一次。
- **schema 版本化**：按列名指纹选用对应版本的映射；认不出的文件隔离并告警。
- **校验**：不合格的数据先隔离，不丢弃。
- **对齐**：时间（统一 HKT、重采样）、空间（映射到 18 区 / 网格）、实体（统一名称和编码）。

### 5.4 存储层（D05）

- 一个 PostgreSQL 实例，按 schema 做逻辑隔离：

| schema | 写入方 | 读取方 |
|---|---|---|
| `catalog` | catalog | 全部 |
| `raw` | ingest / rawstore | process |
| `staging` / `core` | process | analytics、query |
| `mart` | analytics-worker | query |
| `ops` | 全部（运行记录、outbox） | 全部 |

- 时间序列用 TimescaleDB 超表；空间数据用 PostGIS。
- 访问方式：统一用 Spring `JdbcClient` 写 SQL，批量写入用批处理或 PostgreSQL `COPY`；V1 不用 JPA（ADR-010）；数据库结构由 Flyway 统一管理。

### 5.5 衍生层（D07）

由 Python worker 实现，方向如下：

- 重采样汇总（也可以直接用 Timescale 连续聚合）。
- 基线：按"每周的第几个小时"统计历史分布，节假日单独算。
- 异常：robust z-score / MAD。
- 关联：滞后相关矩阵、事件窗口前后对比。
- 所有算法对任意指标通用；结果带 `run_id`、`algo_version`。

### 5.6 服务层（D08）

方向如下：

- 指标目录 API。
- 时间序列查询（指标 / 实体 / 时间范围 / 粒度）。
- **多指标对齐查询**（平台最有特色的接口）。
- 后期：实时推送（SSE / WebSocket）、静态导出。

---

## 6. 应用架构

### 6.1 模块化单体（Spring Modulith）

```
city-pulse-app（单个 Spring Boot 应用）
├── catalog    数据集注册表、映射配置、数据字典
├── ingest     Connector、调度、补数任务
├── rawstore   对象存储读写、raw_file 清单
├── process    解码 → 映射 → 校验 → 对齐
├── core       统一数据模型（observation、维度表）
├── query      对外只读 API
└── shared     通用类型（时间粒度、ID、错误码）
```

**模块规则**：

1. 每个模块只对外暴露 `api` 包，`internal` 包对其他模块不可见。
2. 模块之间只通过**事件**或**公开接口**通信，不直接访问对方的表。
3. 用 `ApplicationModules.verify()` 测试守住模块边界，在 CI 中强制执行。
4. 用 Modulith 自动生成模块关系图，纳入文档。

### 6.2 按角色部署

仍然只打一个 jar，用 profile 控制启用哪些模块：

| 角色 | 启用模块 |
|---|---|
| `all`（V1 默认） | 全部 |
| `ingest` | catalog、ingest、rawstore |
| `process` | catalog、process、core |
| `api` | catalog、query |

### 6.3 以后拆分的目标形态

```
catalog-service    数据集注册表、元数据、映射配置
ingest-service     Connector、调度、写原始层
process-service    解码、映射、校验、对齐
analytics-worker   (Python) 基线 / 异常 / 关联
query-api          对外查询（只读）
gateway            统一入口、限流
```

拆分时只按需引入 Spring Cloud 组件。服务发现、配置优先用部署平台自带的能力（Docker Compose / K8s）。

### 6.4 Java 与 Python 的边界

| 约定 | 内容 |
|---|---|
| 数据库 | Java 侧 Flyway 统一管理结构；Python 只读 `core`、只写 `mart` |
| 事件 | 格式用 JSON Schema 描述，放在共享的 `contracts/` 目录，两边都按这份定义校验 |
| 重算 | worker 合并同一指标的重算窗口后再计算 |

---

## 7. 事件机制

### 7.1 两类事件

| | 模块间事件（Java 内部） | 集成事件（Java → Python） |
|---|---|---|
| 例子 | `RawFileLanded` | `ObservationsUpserted` |
| V1 机制 | Spring Modulith 事件发布注册表（JDBC），和业务数据同一事务落库，未完成的自动重发 | 自建 `outbox_event` 表，Python 轮询 |
| 以后换 MQ | Modulith 事件外发（`@Externalized`）发到 Kafka | 转发器或 Debezium CDC 发到 Kafka |

### 7.2 集成事件表（概念级）

```
outbox_event(id, event_type, event_key, payload, schema_ver,
             status, attempts, available_at, created_at)
```

- 领取方式：`SELECT ... FOR UPDATE SKIP LOCKED`，支持多个 worker 同时运行。
- 可选：`LISTEN/NOTIFY` 唤醒 worker，轮询作为兜底。
- **投递语义为"至少一次"**，所有消费方必须幂等。

### 7.3 初版事件清单

| 事件 | 发出方 | 消费方 | 含义 |
|---|---|---|---|
| `RawFileLanded` | rawstore | process | 原始文件已落地（产生新版本） |
| `RawBundleLanded` | rawstore | process | 一个存档包落地完成（D03 §6.3） |
| `RawTimelineAdjusted` | rawstore | process | live / refetch 触发了向前延伸或拆分，带受影响区间（D03 §7） |
| `RawFileQuarantined` | rawstore（采集校验不过、同刻冲突）/ process（解析失败） | 运维 / 告警 | 带 `stage` 字段区分：`ingest` / `timeline` / `process` |
| `ObservationsUpserted` | process | analytics-worker | 某指标某时间范围的数据已更新 |

> 完整事件清单和格式见 D06。

---

## 8. 调度

| 场景 | 机制 |
|---|---|
| 日常增量 | 按 catalog 动态注册的定时任务（`TaskScheduler`）+ ShedLock（多实例时同一任务只执行一次），见 D02 §10 |
| 历史补数 | Spring Batch（分块处理、断点续跑） |
| 事件驱动处理 | 事件监听（Modulith / outbox） |

---

## 9. 技术选型

| 类别 | 选型 | 备注 |
|---|---|---|
| 语言 | Java（主体）+ Python（分析 worker） | ADR-001 |
| JDK | **25 LTS** | ADR-007 |
| 应用框架 | **Spring Boot 4.x** + Spring Modulith（与 Boot 4 配套的版本） | ADR-002、ADR-007 |
| 批处理 / 调度 | Spring Batch、ShedLock | |
| 文件解析 | Apache POI、Jackson（JSON/XML）、Commons CSV | |
| 数据库 | PostgreSQL + TimescaleDB + PostGIS | 默认，待确认 |
| 原始文件存储 | `BlobStore` 接口（S3 语义）：V1 本地文件系统实现 → 需要时换 SeaweedFS / S3 | ADR-004；MinIO 社区版已停止维护，不采用 |
| 数据访问 | Spring `JdbcClient`（不用 JPA） | ADR-010 |
| 构建 | Maven（含 Wrapper） | ADR-009 |
| HTTP 客户端 | Spring `RestClient` + JDK HttpClient | D09 §4 |
| 数据库迁移 | Flyway | |
| 缓存 | V1 不引入；查询 API 出现热点时再加 Redis | ADR-008 |
| 事件 | Modulith 事件注册表 + Outbox 表 → 以后 Kafka / Redpanda | ADR-003 |
| 分析 | pandas、numpy、scipy、statsmodels | |
| 监控 | Micrometer + Prometheus + Grafana | |
| 测试 | JUnit、Testcontainers、Modulith 测试、契约测试 | |
| 部署（V1） | Docker Compose | |

---

## 10. 部署（V1 概要）

```
docker compose
├── postgres     (TimescaleDB + PostGIS)
├── (无对象存储服务：原始文件写在挂载卷 ./data/raw，ADR-004)
├── city-pulse-app   (Spring Boot, role=all)
├── analytics-worker (Python)
└── (可选) prometheus + grafana
```

---

## 11. 横切关注点

| 关注点 | 方向 |
|---|---|
| 可观测性 | 结构化日志；每次运行都有运行记录（任务、数据集、文件数、耗时、结果）；关键指标：采集成功率、数据新鲜度、隔离文件数 |
| 数据血缘 | `source_file_id` 贯穿各层；Mart 层带 `run_id`、`algo_version` |
| 数据质量 | 校验规则写在注册表里；隔离区 + 告警 |
| 配置与密钥 | 环境变量注入；密钥不进仓库 |
| 测试 | 模块边界测试、契约测试、基于真实样本文件的解析回归测试 |
| 合规 | 遵守 DATA.GOV.HK 使用条款，在展示端标注数据来源 |

---

## 12. 演进路线

| 阶段 | 存储 | 调度 / 事件 | 应用形态 | 定位 |
|---|---|---|---|---|
| **V1 作品集** | PG（Timescale + PostGIS）+ 本地文件系统 | 动态定时任务、Spring Batch、Outbox | 模块化单体（role=all） | 单机能跑，边界清楚 |
| **V2 工程化** | 同上，S3 / 托管 PG | 引入 Kafka / Redpanda，接上游推送 | 按角色拆分 2～3 个服务 | 有监控、能部署 |
| **V3 平台化** | 按需加 ClickHouse / Iceberg | 告警、数据契约 | 完整服务化 + 网关 | 开放 API、多人协作 |

---

## 13. 架构决策记录（ADR）

| 编号 | 决策 | 状态 | 理由 |
|---|---|---|---|
| ADR-001 | 主体用 Java，衍生分析由 Python worker 负责 | ✅ 已定 | 工程能力用 Java 展示，统计分析借 Python 生态 |
| ADR-002 | 先做模块化单体（Spring Modulith），以后沿边界拆分 | ✅ 已定 | 一个人维护成本低，边界由代码强制约束 |
| ADR-003 | V1 事件机制用 Outbox 表起步 | ✅ 已定 | 不引入额外中间件，以后换 MQ 时接口不变 |
| ADR-004 | 数据库：PostgreSQL + TimescaleDB + PostGIS；原始文件：`BlobStore` 接口，V1 用本地文件系统，以后换 SeaweedFS 或 S3 | ✅ 已定 | 一个 PG 实例覆盖关系、时序、空间三类需求；MinIO 社区版 2025 年底起停止维护，不再采用；按 S3 语义抽象，换实现不改业务代码 |
| ADR-005 | 注册表与映射配置以 YAML 存放在 Git，启动时同步进 catalog 表；以 Git 为准 | ✅ 已定 | 配置变更走代码评审、有完整历史；不需要做管理界面 |
| ADR-006 | 单一仓库（monorepo）：java / python / contracts / datasets / infra / tools / samples / docs | ✅ 已定 | 跨语言约定和配置可以在同一次提交里改；一个人维护一个仓库成本最低 |
| ADR-007 | Spring Boot 4.x + JDK 25 LTS | ✅ 已定 | Boot 4 最低要求 Java 17，对 Java 25 一等支持；25 是当前最新 LTS |
| ADR-008 | 不引入 NoSQL；V1 不引入 Redis | ✅ 已定 | 见 §13.3 |
| ADR-009 | 构建工具用 Maven | ✅ 已定 | 见 D09 §3.1 |
| ADR-010 | 数据访问用 `JdbcClient` + Flyway，V1 不用 JPA | ✅ 已定 | 见 D09 §3.1 |

### 13.1 ADR-005 的约束

1. 运行时以 Git 中的 YAML 为准，数据库里的 catalog 表只是加载后的视图；**不在运行时修改配置**。
2. YAML 的格式由 JSON Schema 约束（放在 `contracts/catalog/`），CI 和应用启动时都校验，不合法则失败。
3. 每次加载记录 commit 和内容哈希（`catalog.config_revision`），任何数据都能追溯到当时用的配置版本。
4. 以后如果需要在线编辑，再加管理界面，也只是"生成 PR"，不直接写库。

### 13.2 ADR-006 仓库结构

```
City-Pulse-ISP/
├── java/          Spring Boot 模块化单体（构建工具在 D09 定）
├── python/        analytics-worker
├── contracts/     跨语言约定：events/ 事件 JSON Schema，catalog/ 注册表 YAML 的 JSON Schema
├── datasets/      注册表与映射配置 YAML（ADR-005，结构见 D01 §6.1）
├── infra/         docker compose、监控配置
├── tools/         一次性脚本（如 fetch_samples.py），不属于产品代码
├── samples/       样本数据；只有 README 入库，样本文件和 manifest.json 都留在本地
└── docs/          设计文档（D00～D09、R01…）与 ADR
```

约定：
- **大文件不入库**：存档包、全量 CSV 等样本只留在本地；解析回归测试用截取后的小样本，放在各模块自己的测试资源目录。
- **证书、密钥不入库**：Zscaler 根证书在仓库之外（`~/certs/`），由部署环境挂载（D02 §8.2）。
- **CI 按路径触发**：改 `java/` 只跑 Java 流水线；改 `contracts/` 或 `datasets/` 时两边都跑校验。

### 13.3 ADR-008 不引入 NoSQL 和 Redis（V1）

| 可能的需求 | 现有方案已覆盖 |
|---|---|
| 半结构化字段（各数据集的其余字段、事件 payload） | PG 的 `jsonb` |
| 时间序列 | TimescaleDB 超表 + 连续聚合 |
| 空间查询 | PostGIS |
| 原始文件 | `BlobStore`（ADR-004） |
| 分布式锁 | ShedLock 的 JDBC 实现 |
| 事件队列 | Modulith 事件注册表 + outbox 表（ADR-003） |
| 任务领取 | `FOR UPDATE SKIP LOCKED` |

**什么时候再引入 Redis**：查询 API 出现明显的热点读（例如首页的"城市脉搏"总览被频繁请求），或者 API 需要按用户限流。届时只作为缓存，**不存任何唯一的数据**，丢了可以从 PG 重建。

**什么时候考虑别的库**：单表数据量大到 PG 的分析查询明显变慢（例如车速这类分钟级数据接入多年之后），再评估 ClickHouse（D00 §12 V3）。

---

## 14. 风险与应对

| 风险 | 影响 | 应对 |
|---|---|---|
| 数据字典多为 PDF，需要人工转换 | 接入每个数据集都有人工成本 | 映射配置模板化；先接少量数据集验证框架 |
| 数据集列名、格式随时间变化 | 补数时解析失败 | schema 指纹 + 映射版本化 + 隔离告警 |
| 部分数据只有当前状态、没有历史 | 事件起止时间无法还原 | 快照比较推导事件；必要时用其他来源补充 |
| 数据粒度不一致（如日 vs 月） | 跨数据集对齐困难 | 对齐层统一处理重采样，并在查询结果中标注粒度 |
| 高频快照产生大量小文件 | 存储和清单膨胀 | 内容去重 + 按天打包 |
| 一个人维护成本 | 进度受影响 | 先单体、先少量数据集；基础设施只按需引入 |

---

## 15. 下一步

1. 评审本文档（ADR-001～008 均已于 2026-12-11 定稿）。
2. 选定首批 2～3 个数据集作为样本，查看真实文件结构。
3. 按 D01 → D02 → D03 → D04 → D05 → D06 → D07 → D08 → D09 的顺序逐层写分册。
4. 分册评审通过后，再进入实现。

---

## 附录 A：术语表

| 术语 | 含义 |
|---|---|
| 数据集注册表（catalog） | 登记所有数据集的来源、形态、映射、规则的配置中心 |
| 映射配置 | 描述某数据集的字段如何转成统一模型的配置 |
| 数据形态 | 快照型 / 事件型 / 统计型 / 参考型 |
| Raw / Staging / Core / Mart | 原始层 / 结构化明细层 / 统一模型层 / 分析结果层 |
| Outbox | 把事件和业务数据写在同一事务里，再异步投递的模式 |
| claim-check | 消息只带文件指针，文件本身存在对象存储里 |
| 幂等 | 同一操作执行多次，结果与执行一次相同 |
| 补数（backfill） | 抓取历史时间段的数据 |

## 附录 B：参考

- DATA.GOV.HK API 规范（含历史存档 API）：https://data.gov.hk/en/help/api-spec

---

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 草案 |
| v0.2 | 2026-12-11 | §4.2 新增明细型（record）；§5.1 Connector 与 D02 对齐（去掉 `ZipBundleConnector`，并入 `ArchiveConnector`；新增 `ParamApiConnector`）；§8 日常调度改为动态注册；文档体系更新 R01、D01、D02 状态 |
| v0.3 | 2026-12-11 | ADR-005（YAML 放 Git）、ADR-006（monorepo）定稿；新增 §13.1 / §13.2；§4.1 同步 |
| v0.4 | 2026-12-11 | ADR-004（PG + Timescale + PostGIS，原始文件用 BlobStore，V1 本地文件系统）、ADR-007（Spring Boot 4.x + JDK 25）、ADR-008（不引入 NoSQL / Redis）定稿；§9 / §10 / §12 同步去掉 MinIO |
| v0.5 | 2026-12-11 | 新增 §0.1 文档分层约定、§0.2 待迁移内容清单 |
| v0.6 | 2026-12-11 | §0.2 迁移完成；文档体系加入数据集档案、参考数据档案，更新 D01 / D02 / D09 状态 |
| v0.7 | 2026-12-11 | 配合 D03：§5.2 路径、清单表、压缩改为引用 D03；§7.3 新增 `RawBundleLanded`；文档体系更新 D03 状态 |
| v0.8 | 2026-12-11 | ADR-009（Maven）、ADR-010（JdbcClient + Flyway，不用 JPA）定稿；§5.4、§9 同步 |
| v0.9 | 2026-12-11 | §13.2 samples/ 只提交 README（manifest.json 体积大，不入库） |
| v0.10 | 2026-12-14 | RV01：§4.2 事件型改为只描述源数据，删除重复的明细型行；§0 文档体系新增评审记录类别和 RV01；D01 / D02 / D03 状态更新 |
| v0.11 | 2026-12-14 | RV02：§5.1 `HttpFileConnector` 描述同步；§7.3 新增 `RawTimelineAdjusted`，`RawFileQuarantined` 的 `stage` 增加 `timeline`；文档体系加入 RV02、更新 D01 / D02 / D03 状态 |
| v0.12 | 2026-12-14 | §0.1 新增文档类别"实施计划 P"；文档体系加入 P01 |
