# City Pulse 香港城市脉搏

将香港政府开放数据（DATA.GOV.HK）汇聚到**同一条 HKT 时间轴与统一空间/实体维度**上，打通从多源采集、原始归档、声明式清洗、TimescaleDB 时序存储，到 Python 跨领域衍生分析与交互式双领域看板的完整数据工程闭环。

> 个人工程作品集项目，按单机可部署生产标准演进：Spring Modulith 模块化单体 + Flyway 跨语言数据契约 + 全栈 Docker Compose + GitHub Actions CI。

## 已落地能力与真实数据洞察

系统目前已完成 **2 个异构香港政府开放数据集** 的端到端接入（均遵循「先设计 11 节全链路数据集档案，再声明式落盘开发」流程）：

| 领域 | 数据集 | 源站与频率 | 核心数据规模与前端呈现 | 衍生与跨领域洞察（Python → `mart.*`） |
|---|---|---|---|---|
| **气象监测** | `hko.regional_weather` 各区天气（5 要素） | 香港天文台（HKO），10 分钟 / 小时 | 6 项气象指标、65 个官方站 WGS84 坐标；4 视角看板（全港对比 / 全港地图 / 单站脉搏 / 城市洞察） | **香港城市热岛指数（UHI）**（剔除山地站海拔干扰）、空间 MAD 与短时突变双检测器、HKT 自然日汇总 |
| **口岸客流** | `immd.daily_passenger` 口岸每日出入境人次 | 入境事务处（ImmD），每日全量累积 | 8 项客流指标、2021–2026 全量 25.7 万+ 观测点；16 口岸排行、6 年无截断趋势、单口岸客群构成与 CSV 导出 | 近 90 天周末日均较工作日溢价 **`+30.5%`**；皇岗口岸（合并原 `Lok Ma Chau`）2026-10-12 升级后日均增长 **`+142.3%`**；**恶劣天气 × 口岸客流**跨领域对照 |

> 其余首批调研数据集（`aahk.flight` 机管局航班、`censtatd.visitor` 统计处旅客统计）已完成样本调研与档案初稿，见 [数据集档案索引](docs/datasets/README.md)。

## 系统架构与数据流

```mermaid
flowchart LR
    Sources["DATA.GOV.HK 开放数据源\n(HKO 天气 / ImmD 口岸客流)"]
    Ingest["Java Ingest\n(条件请求 / 哈希去重 / 存档解包)"]
    Raw["RawStore\n(本地 Zstd Blob + raw.* 清单)"]
    Process["Java Process\n(YAML 声明式映射 / 别名归一化 / split_by)"]
    Core[("PostgreSQL 17 + TimescaleDB\ncore.observation 超表")]
    Python["Python Analytics Worker\n(只读 core.* · 只写 mart.* · 零 DDL)"]
    Mart[("mart.* 衍生层\nUHI / 异常 / 口岸节律与跨领域")]
    Query["Java Query API\n(/api/v1/* 只读接口)"]
    Web["React 19 + ECharts 6\n双领域看板 (Nginx :8088)"]

    Sources --> Ingest --> Raw --> Process --> Core
    Core --> Python --> Mart
    Core --> Query
    Mart --> Query
    Query --> Web
```

## 核心工程亮点

- **强约束模块化单体（Spring Modulith 2.2）**：Java 侧拆分为 `shared`、`catalog`、`rawstore`、`ingest`、`core`、`process`、`query` 7 个模块，仅暴露 `@NamedInterface("api")`，由 `ModularityTests` 在每次构建强制校验零跨模块内部依赖；全栈通过 **111 个 Java 测试**（含 Testcontainers PG17 集成测试）与 **14 个 Python 单测**。
- **跨语言数据边界与血缘审计**：DDL 100% 由 Java Flyway（`V0`–`V8`）管理；Python `analytics-worker` 严格只读 `core.*`、只写 `mart.*` 且按 `metric_prefix` 隔离各领域任务，所有结果行带 `run_id` 与 `algo_version` 并支持幂等重跑。
- **YAML 声明式接入与实体归一化**：新增第 2 个数据集 `immd.daily_passenger` 时仅升级通用 `CsvMapper`（纯日期解析、维度拆指标 `split_by`、历史实体更名归并 `entity.aliases` 如 `Lok Ma Chau` → `Huanggang`、`Macau` → `Macao`），`ingest`、`rawstore`、`core` 与基础 `query` 零改动复用。
- **性能与前端工程化**：`CoreRepository` 采用 5,000 行主键排序分片 upsert（25.7 万点实库落盘 ~5.2s）；前端按 `datasetId` 严格隔离双领域、`echarts/core` 按需加载（核心 chunk 稳定 `458 kB`、0 超限警告）、全量 6 年序列按 HKT 自然年分片拉取避免 10k 截断，桌面与移动端零横向溢出。

## 技术栈

- **后端（`java/`）**：Java 25 LTS · Spring Boot 4.2 · Spring Modulith 2.2 · Maven Wrapper · `JdbcClient` + Flyway（`V0`–`V8`）· PostgreSQL 17（TimescaleDB + PostGIS）· Jackson 3 · Testcontainers 2
- **前端（`web/`）**：React 19 · TypeScript 5.8 · Vite 6 · Tailwind CSS v4 · ECharts 6（`echarts/core` 按需加载）· Nginx
- **分析层（`python/`）**：Python 3.13 · `uv` · `psycopg 3` · `numpy` · `pydantic-settings` · `pytest`
- **部署与质量保障**：Docker Compose（开发模式 / `--profile full` 全栈四服务）· GitHub Actions CI（Java + Web + Python + Docker Build）· PostgreSQL + 原始层一键备份脚本

架构演进决策记录见 [D00 总体架构](docs/D00-architecture-overview.md) §13。

## 看板预览

> 可在本地运行后访问 `localhost:8088`（Docker 全栈）或 `localhost:5173`（开发模式），通过顶部主导航在「**气象监测**」与「**口岸客流**」两个领域间切换，所有筛选状态与 URL 实时同步（如 `?domain=border&brange=90d&cp=control_point%3ALo%20Wu`）。

<!-- 截图就绪后可取消下方注释并放置图片至 docs/assets/
![气象监测与全港地图](docs/assets/weather-overview.png)
![城市热岛与异常洞察](docs/assets/weather-insights.png)
![口岸客流趋势与跨领域深度洞察](docs/assets/border-flow.png)
-->

## 快速启动

### 方式一：全栈 Docker Compose 一键部署（推荐用于演示或单机运行）

```bash
# 1. 复制环境变量模板并按需修改密码与端口
cp infra/.env.example infra/.env

# 2. 一键构建并启动 db + app + web + analytics（常驻每 30 分钟自动刷新 mart.*）
docker compose -f infra/compose.yaml --profile full up -d --build

# 浏览器打开 localhost:8088（端口可在 infra/.env 通过 CITYPULSE_WEB_PORT 调整）
```

常用运维命令：

```bash
# 查看全栈容器健康状态
docker compose -f infra/compose.yaml --profile full ps

# 手动触发一次衍生分析（含天气 + 口岸跨领域 4 个 job）或查看运行历史
docker compose -f infra/compose.yaml --profile full run --rm analytics citypulse-analytics run --window 7d
docker compose -f infra/compose.yaml --profile full run --rm analytics citypulse-analytics list-runs

# 一键备份数据库（pg_dump -Fc）与原始层（data/）至 backups/<timestamp>/
bash infra/scripts/backup.sh
```

### 方式二：本地开发模式（仅数据库跑容器，应用本机直跑）

```bash
# 1. 启动本地 PostgreSQL (TimescaleDB + PostGIS)
cp infra/.env.example infra/.env
docker compose -f infra/compose.yaml up -d db

# 2. 启动 Java 后端（local profile，监听 8080，开放 /admin/* 手工触发接口）
cd java && ./mvnw spring-boot:run -Dspring-boot.run.profiles=local

# 3. 启动前端开发服务器（监听 5173，自动将 /api 代理到 8080）
cd web && npm install && npm run dev

# 4. 手动运行 Python 衍生分析（默认跑 daily_summary, uhi, anomaly, border_flow）
cd python && uv run citypulse-analytics run --window 7d
```

全量验证命令：
- 后端：`cd java && ./mvnw verify`（111 tests，含 `ModularityTests` 与 Testcontainers PG17 集成测试）
- 前端：`cd web && npm run build`（含 `tsc --noEmit`，0 `>500 kB` chunk 警告）
- Python：`cd python && uv run pytest`（14 tests）

## 文档体系

### 架构与设计文档（推荐阅读顺序）

| 顺序 | 文档 | 内容 | 版本 |
|---|---|---|---|
| 1 | [D00 总体架构](docs/D00-architecture-overview.md) | 目标、原则、分层、核心概念、ADR、文档分层约定（§0） | v0.13 |
| 2 | [D01 数据集注册表](docs/D01-dataset-registry.md) | catalog 概念模型、四个分类维度、schema 版本、配置骨架、参考数据规则 | v0.9 |
| 3 | [D02 采集层](docs/D02-ingestion.md) | Connector、任务模型、变化判断、按发布方式的采集策略、结果分类与重试、存档补数 | v0.11 |
| 4 | [D03 原始层](docs/D03-raw-layer.md) | 版本时间线与去重、清单表、存档包、BlobStore、一致性与保留 | v0.6 |
| 5 | [D04 处理层](docs/D04-processing.md) | 解码器、YAML 声明式映射（`split_by` / 别名归一化 / 纯日期）、缺测规则、状态表与事务隔离 | v0.2 |
| 6 | [D05 统一数据模型](docs/D05-data-model.md) | `core` 维度表、TimescaleDB 超表 `observation`、并发防死锁与幂等写入 | v0.1 |
| 7 | [D07 衍生分析层](docs/D07-analytics.md) | `mart.*` 表模型（`V7`/`V8`）、领域隔离、UHI、异常检测与口岸跨领域分析 | v0.2 |
| 8 | [D08 服务层 API](docs/D08-query-api.md) | `/api/v1` 目录、时序、最新快照与 `/api/v1/analytics/*`（含 `border-insights`）只读接口规范 | v0.4 |
| 9 | [D09 部署与运维](docs/D09-deployment-ops.md) | 四服务全栈 Compose、Profile 与密钥边界、健康检查、GitHub Actions CI、备份与恢复 | v0.2 |

### 数据集档案、实施计划与评审

- [数据集档案索引](docs/datasets/README.md)：含 11 节全链路设计模板；已落地 [hko.regional_weather](docs/datasets/hko.regional_weather.md)（v1.0）与 [immd.daily_passenger](docs/datasets/immd.daily_passenger.md)（v1.2），待接入 [aahk.flight](docs/datasets/aahk.flight.md) 与 [censtatd.visitor](docs/datasets/censtatd.visitor.md)
- [参考数据档案](docs/reference/README.md)：源站、口岸、气象站（65 个天文台官方气象站 WGS84 坐标参考表）
- 实施计划：[P01 采集与原始层](docs/plans/P01-step3-ingest-rawstore.md) · [P02 天气垂直切片](docs/plans/P02-step4-weather-vertical-slice.md) · [P03 前端看板](docs/plans/P03-step5-web-dashboard.md) · [P04 前端打磨](docs/plans/P04-frontend-polish.md) · [P04-b 全港站点地图](docs/plans/P04b-station-map-view.md) · [P05 Python 分析层与洞察视图](docs/plans/P05-step6-python-analytics.md) · [P06 全栈部署与 CI](docs/plans/P06-step7-deployment-ci.md) · [P07 口岸客流接入与跨领域分析](docs/plans/P07-immd-daily-passenger.md)
- 调研与评审：[R01 首批样本调研](docs/R01-sample-findings.md) · [RV01](docs/reviews/RV01-design-review.md) · [RV02](docs/reviews/RV02-design-review.md) · [RV03](docs/reviews/RV03-design-review.md)

## 仓库结构

```
java/                  Spring Boot 4.2 + Spring Modulith 模块化单体、Flyway V0~V8、Dockerfile
web/                   React 19 + TypeScript + Vite + Tailwind + ECharts 双领域看板、Dockerfile
python/                Python 3.13 + uv 衍生与跨领域分析 worker、常驻定时 Dockerfile
contracts/             注册表 YAML 的 JSON Schema
datasets/              源站与数据集注册、YAML 字段映射配置（hko.regional_weather / immd.daily_passenger）
infra/                 Docker Compose、Nginx 反代配置、.env.example 与 backup.sh
.github/workflows/     GitHub Actions CI（Java / Web / Python / Docker Build）
docs/                  设计文档（D00～D09）、实施计划（P01～P07）、数据集档案与评审记录
tools/                 一次性脚本（fetch_samples.py：抓取样本）
AGENTS.md              AI 协作规范与工程约束
```

## 数据来源与合规

数据来自 [DATA.GOV.HK](https://data.gov.hk) 及各发布机构（香港天文台 HKO、香港入境事务处 ImmD 等），使用须遵守 DATA.GOV.HK 使用条款。
