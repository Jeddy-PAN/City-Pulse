# D01 数据集注册表与映射配置

| 项目 | 内容 |
|---|---|
| 文档编号 | D01 |
| 版本 | v0.9 |
| 日期 | 2026-12-11 |
| 上游文档 | D00 总体架构 |
| 下游文档 | D02 采集层、D04 处理层、D05 数据模型 |
| 相关档案 | `docs/datasets/`（数据集档案）、`docs/reference/`（参考数据档案） |
| 状态 | 初稿，待评审；数据集专属内容已于 v0.6 迁出 |

---

## 0. 范围

本文定义 **catalog 模块**：平台怎么"认识"一个数据源。只写通用规则（D00 §0.1）：

- 数据集档案与 ID 规则；
- 注册表的概念模型（源站、数据集、资源、schema 版本、参考数据）；
- 描述资源的四个分类维度；
- 生命周期与变更检测；
- schema 版本规则；
- 配置的存放方式、目录结构和字段骨架；
- 参考数据与别名规则。

**不在本文**：
- 具体数据集的情况和配置 → `docs/datasets/<dataset_id>.md`；
- 具体参考实体（口岸、源站…）→ `docs/reference/`；
- 字段映射的转换语义 → D04；Core 表结构 → D05；采集执行 → D02。

> 文中出现的具体数据集只作示例，标为"示例"并注明档案。

---

## 1. 数据集档案与 ID

### 1.1 数据集档案

每个接入或评估过的数据集有一份档案 `docs/datasets/<dataset_id>.md`，索引和模板见 `docs/datasets/README.md`。档案写：四个分类维度及依据、样本观察、采集计划及理由、映射要点、覆盖范围、特殊情况、配置草案、待定问题。

**接入流程**：

1. 调研：拉 CKAN 元数据、抓样本、查存档（必要时写一份 R 调研记录）；
2. 按模板写档案，给出四个分类（§3）；
3. 判断能否用现有能力描述：分类取值、Connector（D02 §1.2）、结果类型（D02 §6.1）都够用 → 只写档案和 YAML；装不下 → **先改通用文档并记修订**，再写档案（D00 §0.1 规则 3）；
4. 在 `datasets/<dataset_id>/` 下写 YAML，CI 校验通过；
5. 状态从 `draft` 改为 `active`。

### 1.2 ID 命名规则

| 对象 | 规则 | 示例 |
|---|---|---|
| `source_id` | 发布方或服务简称，小写 snake_case | `hko`、`datagovhk_archive` |
| `dataset_id` | `<发布方简称>.<数据集短名>` | `immd.daily_passenger` |
| `resource_id` | `<dataset_id>.<资源短名>` | `hko.regional_weather.temperature` |
| 参考实体 | `<类型前缀>_<名称>`，大写 | `CP_HUANGGANG` |
| 指标 `metric_id` | `<领域>.<指标>[.<细分>]` | `border.passengers.hk_residents` |

ID 一经启用**不再修改**：URL、标题、发布方名称变了都不改 ID（变化记在 `url_history` 或别名里）。

---

## 2. 概念模型

```
Source（源站）
  └── Dataset（平台数据集：一个或多个 CKAN 数据集的聚合）
        └── Resource（资源：一个可下载的文件或一个 API 端点 + 固定参数）
              ├── Variant（语言变体：en / tc / sc，可选）
              ├── SchemaVersion（schema 版本，按生效日期划分）
              │     └── Mapping（映射配置；多个版本可共用一份）
              └── Coverage（实际可用的时间范围）

ReferenceData（参考数据：被多个数据集引用的实体）
  └── Alias（别名，带生效期）
```

### 2.1 Source 源站

源站是**网络层面**的单位：限速、证书、健康状态都按源站管理。具体源站见 `docs/reference/sources.md`。

| 字段 | 说明 |
|---|---|
| `source_id` | 主键 |
| `hosts` | 包含的主机名 |
| `rate_limit` | 每秒请求数 / 并发；源站未公布时取保守值 |
| `tls_profile` | 用哪套信任库（D02 §8） |
| `user_agent` | 请求头标识，默认取全局配置 |
| `health` | 运行时状态（不写在配置里）：`healthy / degraded / down` |

### 2.2 Dataset 数据集

平台数据集是**分析上的一个主题**，可以聚合多个 CKAN 数据集。

| 字段 | 说明 |
|---|---|
| `dataset_id` | 平台内部 ID（§1.2） |
| `ckan_id` | 对应一个 CKAN 数据集时写在这里；对应多个时写在各资源上 |
| `provider` | 发布机构 |
| `title_en / title_tc` | 标题 |
| `data_dictionary_url` | 数据字典链接（多个 CKAN 数据集时写在资源上） |
| `status` | `draft / active / superseded / retired`（§4） |
| `successor_id` | 被哪个数据集接替 |
| `license_note` | 使用条款与署名要求 |

> 示例：`hko.regional_weather` 聚合了 5 个 CKAN 数据集（每个天气要素一个），见其档案。

### 2.3 Resource 资源

资源是**采集的最小单位**：一个 Resource 对应一种"要去抓的东西"。同一个 API 端点，固定参数不同（例如到港 / 离港）就是不同资源。

| 字段 | 说明 |
|---|---|
| `resource_id` | §1.2 |
| `ckan_id` / `data_dictionary_url` | 数据集聚合多个 CKAN 数据集时填写 |
| `url` / `url_template` + `params` | 静态 URL，或者带参数的模板及参数定义 |
| `url_history` | 历史 URL 及其生效期（补数时拿旧 URL 查存档） |
| `format` | `csv / json / xml / xlsx / zip` |
| `encoding` | 声明的编码；BOM 由处理层识别 |
| `variants` | 语言变体；**数值只采一个主变体（en）**，其他变体只用于取中文标签。非主变体默认**每周抓一次**，可用 `variants.<lang>.schedule` 覆盖，也可通过 `IngestFacade` 手动触发（例如更新 schema 配置时顺手抓一次）。没有语言变体的资源，版本键里的 variant 固定为 `default` |
| `classification` | 四个分类维度（§3） |
| `schedule` | 采集计划（语义见 D02 §5） |
| `freshness` | 预期更新间隔，用于新鲜度告警（D02 §12） |
| `backfill` | 补数方式和范围 |
| `finalize` | 分区定稿规则（只用于 `partitioned`，D02 §5.3） |
| `hash_scope` | 判断变化时只看哪部分内容（D02 §3.2） |
| `validators` | 采集时的轻量内容校验（D02 §7） |
| `schema_versions` | schema 版本列表（§5） |

### 2.4 SchemaVersion 与 Mapping

| 字段 | 说明 |
|---|---|
| `effective_from` | 生效日期，优先取存档 API 返回的 `data-dictionary-dates` |
| `header_fingerprint` | **规范化后**的列名哈希（§5.2） |
| `mapping_ref` | 指向对应版本的映射配置文件 |

多个 SchemaVersion 可以引用**同一份**映射：版本记录按字典日期如实保留，方便追溯；映射内容相同就不重复写。

### 2.5 Coverage 覆盖范围

运行时由系统维护，不手写：

| 字段 | 说明 |
|---|---|
| `available_from` / `available_to` | 实际拿到的数据的时间范围 |
| `grain` | 原生时间粒度 |
| `gaps` | 已知缺口 |

服务层做多数据集对齐查询时，用它自动求**时间交集**（D00 §5.6）。

---

## 3. 分类维度

一个资源用**四个互相独立的维度**描述。每个维度决定不同层的行为：

| 维度 | 取值 | 决定什么 | 用在哪层 |
|---|---|---|---|
| **数据形态** `shape` | `snapshot` 快照 / `event` 事件 / `statistic` 统计 / `reference` 参考 / `record` 明细 | 怎么转成时间序列（只描述源数据本身） | 处理层 |
| **发布方式** `publication` | `overwrite` 覆盖 / `rolling` 滚动窗口 / `cumulative` 累积全量（需声明 `revisions`）/ `partitioned` 按时间分区 | 怎么轮询、怎么去重 | 采集层 |
| **接入方式** `access` | `static_file` 固定 URL / `param_api` URL 模板展开 | 用哪个 Connector | 采集层 |
| **可补数性** `backfill` | `archive` 有存档 / `self_contained` 文件自带全部历史 / `api_window` API 有回溯窗口 / `none` 不可补 | 补数怎么做 | 采集层 |

> `record` 明细型在 D00 v0.2 新增（示例：`aahk.flight`）。

**补充规则（v0.7，RV01 #1）**：

- **`shape` 只描述源数据本身**。"从快照推导事件"之类是处理层的映射算子（D04），不是一种形态：源数据是快照就标 `snapshot`；
- **`partitioned` 专指按时间分区、会收敛定稿的资源**（D02 §5.3）。以后遇到按静态维度（地区代码等）分区的接口，再把"分区"拆成独立属性（D00 §0.1 规则 3）；
- **`access` 只看要不要展开 URL 模板**：固定 URL 即使带 `?dataType=` 这类固定查询参数，也是 `static_file`；能不能进存档只由 `backfill` 表达；
- 不再有 `on_change`：更新时间不规律只影响轮询间隔，用 `schedule` 表达；
- **`cumulative` 必须声明 `revisions`**：

| `revisions` | 含义 | 处理层 |
|---|---|---|
| `possible`（默认） | 旧内容可能被修订 | 每个新版本整份重新解析 + upsert |
| `none` | 实测确认只追加 | 可以只解析新增部分 |

标 `none` 必须在档案里写明依据；拿不准一律 `possible`，否则会静默丢掉修订。

**`none` 的运行期防线**（给 D04 的约束，RV02 #4.1）：增量解析前先做**前缀断言**——新文件的前 N 行（N = 上一版行数，比较规范化后的内容）必须与上一版一致；不一致 → 告警并自动退回整份解析 + upsert。

### 3.1 怎么判断

| 维度 | 判断方法 |
|---|---|
| shape | 看一行数据描述什么：某时刻的状态 → snapshot；状态的开始 / 结束 → event；某周期的汇总 → statistic；很少变的实体 → reference；一条独立业务记录 → record |
| publication | 隔一段时间下载两次比较：整体替换 → overwrite；窗口滑动、大部分重叠 → rolling；每次返回全部历史 → cumulative；必须按日期参数才能取到不同部分 → partitioned |
| revisions（仅 cumulative） | 比较旧内容是否被改过，**两种对比都要做**：① 相邻两天下载的文件（防"临时数次日修订"）；② 跨度较长的两份文件（防远期回溯重算）。都只在末尾追加、旧内容从未变 → none；有变化或无法确认 → possible |
| access | URL 是否需要按参数展开模板：固定 URL（哪怕带固定查询参数）→ static_file；要按日期等参数生成 → param_api |
| backfill | 依次判断：存档 `list-file-versions` 能查到版本 → archive；文件本身含全部历史 → self_contained；API 支持查历史参数 → api_window；都不是 → none |

每份数据集档案的"分类"一节必须给出四个取值（cumulative 还要给 `revisions`）**和判断依据**。

---

## 4. 生命周期与变更检测

### 4.1 状态机

```
draft ──启用──→ active ──源站改版──→ superseded ──停更──→ retired
                  │                      │
                  └── 同一数据集新增 SchemaVersion（不改状态）
```

| 情况 | 处理 |
|---|---|
| 同一 URL，列结构变了 | 新增 SchemaVersion + 新映射 |
| URL 变了，数据含义不变 | 更新 `url`，旧 URL 进入 `url_history` |
| 发布方改成一个新数据集 | 旧的标 `superseded`，填 `successor_id` |
| 停止更新 | 标 `retired`，停止采集，数据保留 |

### 4.2 元数据同步任务

每天一次，调用 CKAN 的 `package_show`：

- 比较 `metadata_modified`、`announcement`、资源 URL 列表、`update_frequency`；
- 有变化就**只告警，不自动改配置**：配置变更必须人工评审后提交（§6）；
- 结果写一条同步记录，作为变更历史。

> 依据：急症室数据 2025-10 改版换过 URL，City Dashboard 系列 2026-07 改过基础路径，多个数据集已经停更（R01、D00 §14）。

---

## 5. Schema 版本

### 5.1 版本边界从哪来

1. **首选**：存档 API 的 `data-dictionary-dates`（示例：`hko.regional_weather` 气温 `20210519 → 20250312`）；
2. **兜底**：处理层发现 `header_fingerprint` 对不上已知版本时，隔离文件并告警，由人工确认是否是新版本。

### 5.2 列名指纹要先规范化

源文件会出现无害的格式变化（示例：`immd.daily_passenger` 当前文件每行末尾多一个逗号，多出一个空列，2021 年的文件没有）。这类变化不应该被判成新版本，所以计算指纹前先规范化：

1. 去掉 BOM；
2. 去掉首尾空白和引号；
3. 去掉末尾的空列名；
4. 统一大小写和连续空格；
5. 按原顺序拼接后取 SHA-256。

规范化后仍然不同，才视为 schema 变化。

---

## 6. 配置的存放方式（ADR-005）

**决定：YAML 放在 Git 里，启动时同步进 catalog 表。** 状态：✅ 已定（ADR-005，2026-12-11）。

理由：
- 配置变更和代码一样走评审，有完整历史；
- 不需要做管理界面；
- 数据库里的 catalog 表是运行时视图，**以 Git 为准**。

### 6.1 目录结构

```
datasets/
├── sources.yaml                     # 全部源站
├── reference/
│   └── <reference_name>.yaml        # 参考数据（§8），一类一个文件
└── <dataset_id>/
    ├── dataset.yaml                 # 数据集 + 资源
    └── mappings/
        └── <name>.yaml              # 映射
```

映射文件命名：多个 schema 版本共用时用描述性名字（如 `main.yaml`）；各版本不同时按生效月份命名（`vYYYY-MM.yaml`）。

### 6.2 加载规则

- 启动时校验全部 YAML（JSON Schema 校验 + 引用完整性），**任何一个不合法就启动失败**；JSON Schema 放在 `contracts/catalog/`，CI 里也跑同样的校验；
- 按内容哈希判断有没有变化，只更新有变化的条目；
- Git 里删除的条目不物理删除，标记为 `retired`。

---

## 7. 配置骨架

> 字段名是草案，最终以 `contracts/catalog/` 的 JSON Schema 为准（D01-Q5）。具体数据集的完整配置见各档案的"配置草案"。

### 7.1 sources.yaml

```yaml
sources:
  - id: <source_id>
    hosts: [ <host>, ... ]
    rate_limit: { rps: <number>, concurrency: <int> }
    tls_profile: default             # 只是名字，信任库由部署环境提供（D02 §8）
    user_agent: <可选>
```

### 7.2 dataset.yaml

```yaml
dataset:
  id: <dataset_id>
  ckan_id: <可选>
  provider: <provider_id>
  title_en: <...>
  title_tc: <可选>
  data_dictionary_url: <可选>
  status: draft                      # draft / active / superseded / retired
  successor_id: <可选>
  license_note: <可选>

resources:
  - id: <resource_id>
    ckan_id: <可选>
    data_dictionary_url: <可选>
    source: <source_id>
    url: <静态 URL>                  # 与 url_template 二选一
    url_template: <带 {param} 的 URL>
    params:
      <name>: { type: date, format: yyyy-MM-dd, range: [ "D-<n>", "D+<m>" ] }
    url_history:
      - { url: <旧 URL>, valid_to: YYYY-MM-DD }
    variants:
      en: { primary: true }
      tc: { url: <URL>, labels_only: true, schedule: <可选，默认每周一次> }
    format: csv | json | xml | xlsx | zip
    encoding: utf-8
    classification: { shape: <…>, publication: <…>, access: <…>, backfill: <…>, revisions: <…> }   # revisions 只用于 cumulative
    schedule:
      every: <duration>              # 与 cron 二选一，例如 10m
      cron: "<秒 分 时 日 月 周>"
      tz: Asia/Hong_Kong
      partitions: [ "D-3", "D-2", "D-1" ]     # 只用于 partitioned
      stop_after_new_content: daily           # 可选，D02 §5.2
    freshness: { expected_interval: <duration> }
    backfill:
      via: datagovhk_archive         # backfill=archive
      earliest: YYYY-MM-DD           # backfill=archive
      window: [ "D-<n>", "D-1" ]     # backfill=api_window
    finalize: { after_fetches: <int> }        # 只用于 partitioned
    hash_scope:                               # 可选
      select: <JSONPath>
      ignore: [ <field>, ... ]
    validators:
      - { expect_content: csv | json | xml | zip }
      - { json_path: <path>, equals: <value> }
      - { min_size: <bytes> }
      - { min_records: <int>, records_path: <JSONPath，JSON 用> }   # snapshot 的 CSV 默认 1（D02 §7）
    request_rejection:               # 只用于 param_api：哪些响应算参数越界（D02 §6.1）
      - { status: 400, body_contains: "<文本>" }
    schema_versions:
      - { effective_from: YYYY-MM-DD, mapping: mappings/<name>.yaml }
```

**字段约束**（JSON Schema 按这张表写）：

| 条件 | 必填 | 不允许 |
|---|---|---|
| `access: static_file` | `url` | `url_template`、`params` |
| `access: param_api` | `url_template`、`params`；建议配 `request_rejection` | `url` |
| `publication: partitioned` | `url_template`、`params`、`schedule.partitions`、`finalize` | — |
| `publication: cumulative` | `classification.revisions` | — |
| `publication` 不是 cumulative | — | `classification.revisions` |
| `backfill: archive` | `backfill.via`、`backfill.earliest` | `backfill.window` |
| `backfill: api_window` | `backfill.window` | `backfill.via` |
| `backfill: self_contained / none` | — | `backfill` 的任何子项 |
| 所有资源 | `id`、`source`、`format`、`classification`、`schedule`、`freshness` | — |

### 7.3 映射骨架

```yaml
header_fingerprint: sha256:<…>         # 规范化后列名的哈希（§5.2）
columns:
  <源列名>:
    as: <标准字段名>
    type: string | int | decimal | date | datetime
    format: <日期格式，可选>
    ref: <参考数据名，可选>             # 通过别名解析到参考实体（§8）
    codes: { <源值>: <标准值> }         # 可选
metrics:
  - { id: <metric_id>, value: <字段>, dims: [ <字段>, ... ], grain: 10min | hour | day | month }
```

JSON 源用路径代替列名、以及各字段转换的执行语义，在 D04 定。

---

## 8. 参考数据与别名

### 8.1 什么是参考数据

被多个数据集引用的实体（口岸、站点、机场……）。每类参考数据有：

- 配置：`datasets/reference/<name>.yaml`；
- 档案：`docs/reference/<name>.md`，写来源、别名清单和实体变化记录；
- 索引与计划中的参考数据：`docs/reference/README.md`。

### 8.2 实体与别名

```yaml
<reference_name>:
  - id: <PREFIX>_<NAME>
    name_en: <...>
    name_tc: <...>
    <其他属性>: <...>                 # 如所属区、坐标
    aliases:
      - { dataset: <dataset_id>, value: "<原始值>", valid_from: <可选>, valid_to: <可选> }
```

**解析规则**：`(dataset, value, 观测日期)` → 唯一实体。找不到或命中多个，都**隔离并告警，不猜**。

### 8.3 实体变化怎么建模

| 情况 | 建模 |
|---|---|
| 同一实体改名、改拼写 | 新增别名并设生效期，序列连续 |
| 同一实体发生有分析意义的变化（升级、改模式） | 同上，并在 `dim_event` 记一条事件，方便做前后对比 |
| 拆分、合并、被另一个实体替代 | 不同实体，用 `successor_id` 连起来，分析时可选拼接或分开看 |

判断依据（公告、官网说明）写在参考数据档案里。

> 示例：落马洲 → 皇岗（同一口岸 + 启用事件），见 `docs/reference/control_points.md`。

### 8.4 什么时候建参考表

只有在**需要跨数据集对齐**，或者**需要数据里没有的属性**（坐标、所属区）时才建。数据自带的名称能直接做观测对象时，先不建。

> 示例：气象站暂缓建表，见 `docs/reference/weather_stations.md`。

---

## 9. 数据库中的 catalog 表（概念级）

字段细节在 D05 定稿，这里只列表和关系：

```
catalog.source            源站
catalog.dataset           数据集
catalog.resource          资源（含 classification、schedule、backfill 的 JSON）
catalog.resource_url_hist URL 变更历史
catalog.schema_version    schema 版本 → 映射文件 + 指纹
catalog.ref_entity        参考实体（口岸、气象站…）
catalog.ref_alias         别名（dataset, value, valid_from, valid_to → entity）
catalog.coverage          覆盖范围（运行时维护）
catalog.meta_sync_log     元数据同步记录
catalog.config_revision   每次从 Git 加载的版本（commit、哈希、时间）
```

其他模块通过 catalog 的 `api` 包读取，**只有 catalog 写这些表**（D00 §6.1）。

---

## 10. 待定

| 编号 | 问题 | 建议 |
|---|---|---|
| ADR-005 | 配置存放方式 | ✅ 已定：YAML 放 Git，启动时同步（§6） |
| D01-Q5 | 配置字段名和约束（§7）定稿 | ✅ 2026-12-14：`contracts/catalog/sources.schema.json`、`dataset.schema.json` 已按 §7.2 约束表实现；以 Schema 为准，`schema_versions` 留到 D04 写映射时再加进 YAML |

> 原 D01-Q1～Q4 是数据集或参考数据的问题，已迁到对应档案：Q1 → `docs/reference/control_points.md`，Q2 → `aahk.flight`（flight-Q1），Q3 → `hko.regional_weather`（weather-Q1），Q4 → `docs/reference/weather_stations.md`。

---

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 初稿 |
| v0.2 | 2026-12-11 | 自查修正：①§2.4 / §7.2 / §7.3 表头相同的 schema 版本共用一份映射；②§7.4 航班配置补充 `finalize` 和 `hash_scope`；③§7.1 注明限速为保守估计；④§8.2 气象站坐标来源改为待核实，新增 D01-Q4 |
| v0.3 | 2026-12-11 | ADR-005 定稿；§6.2 补充 JSON Schema 的位置 |
| v0.4 | 2026-12-11 | D01-Q1 定稿（落马洲→皇岗为同一口岸 + 启用事件）；§7.3 天气轮询改为 10 分钟；§8.2 气象站表暂缓，D01-Q4 延后 |
| v0.5 | 2026-12-11 | 文首加注：数据集专属章节待迁移（D00 §0.2），内容未改 |
| v0.6 | 2026-12-11 | 迁出数据集专属内容（D00 §0.2）：§1 改为档案与 ID 规则；§2 允许一个平台数据集聚合多个 CKAN 数据集；§3.1 改为分类判断方法；§6.1 / §7 改为通用骨架和字段约束；§8 改为通用参考数据规则；§10 迁出 Q1～Q4 |
| v0.7 | 2026-12-14 | RV01：§2.3 非主变体调度、无变体填 `default`；§3 shape 只描述源数据、`partitioned` 限定为按时间分区、`access` 只看模板、去掉 `on_change`、`cumulative` 新增 `revisions`；§3.1 判断方法同步；§7.2 补 `data_dictionary_url`、`revisions`、`min_records`、变体 schedule，约束表同步；§8.2 别名字段 `source` 改名 `dataset` |
| v0.8 | 2026-12-14 | RV02：§2.3 删除"新 schema 时抓非主变体"，改为每周 + 手动触发；§3.1 `revisions: none` 需相邻两天和长跨度两种对比，新增前缀断言约束；§7.2 新增 `records_path`、`request_rejection`；§9 `ref_alias` 字段改为 `dataset` |
| v0.9 | 2026-12-14 | D01-Q5 定稿：JSON Schema 落地（第 2 步代码） |
