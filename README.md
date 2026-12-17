# City Pulse 香港城市脉搏

把 DATA.GOV.HK 及相关政府开放数据汇聚到**同一条时间轴和同一套空间单位**上，用于数据可视化、跨数据集关联分析，以及观察城市节奏和异常。

> 个人学习 / 作品集项目，目标是逐步演进成可部署的工程项目。

**当前阶段：编码第 5 步已完成（后端天气全链路 + `/api/v1/latest` 100 测试全绿，`web/` 香港天气可视化看板已联调通过），当前推进前端作品集打磨，见 [P04](docs/plans/P04-frontend-polish.md)。**

## 技术栈（已定）

- **后端**：Java 25 · Spring Boot 4.2 · Spring Modulith 2.2（模块化单体）· Maven Wrapper · JdbcClient + Flyway · PostgreSQL 17 + TimescaleDB + PostGIS
- **前端**：React 19 · TypeScript 5.8 · Vite 6 · Tailwind CSS v4 · ECharts 6（位于 `web/`）
- **分析层（规划中）**：Python 分析 worker（`uv` + `psycopg 3`）

决策记录见 `docs/D00-architecture-overview.md` §13。

## 本地快速启动

```bash
# 1. 启动本地 PostgreSQL (TimescaleDB + PostGIS)，首次需先 cp infra/.env.example infra/.env
docker compose -f infra/compose.yaml up -d db

# 2. 启动后端（local profile，默认监听 8080）
cd java && ./mvnw spring-boot:run -Dspring-boot.run.profiles=local

# 3. 启动前端开发服务器（默认监听 5173，并将 /api 代理到 http://localhost:8080）
cd web && npm install && npm run dev
```

全量验证命令：后端 `cd java && ./mvnw verify`，前端 `cd web && npm run build`。

## 文档

### 阅读顺序

| 顺序 | 文档 | 内容 | 状态 |
|---|---|---|---|
| 1 | [D00 总体架构](docs/D00-architecture-overview.md) | 目标、原则、分层、核心概念、ADR、文档分层约定（§0） | 草案 v0.13 |
| 2 | [D01 数据集注册表](docs/D01-dataset-registry.md) | catalog 概念模型、四个分类维度、schema 版本、配置骨架、参考数据规则 | 初稿 v0.9 |
| 3 | [D02 采集层](docs/D02-ingestion.md) | Connector、任务模型、变化判断、按发布方式的采集策略、结果分类与重试、存档补数 | 初稿 v0.11 |
| 4 | [D03 原始层](docs/D03-raw-layer.md) | 版本时间线与去重、清单表、存档包、BlobStore、一致性与保留 | 初稿 v0.6 |
| 5 | [D04 处理层](docs/D04-processing.md) | 解码器、映射配置模型、缺测与质量规则、状态表、事件消费与事务隔离 | 初稿 v0.1 |
| 6 | [D05 统一数据模型](docs/D05-data-model.md) | `core` 维度表、TimescaleDB 超表 `observation`、并发防死锁与幂等写入 | 初稿 v0.1 |
| 7 | [D08 服务层 API](docs/D08-query-api.md) | `/api/v1` 只读目录、单指标时序与最新快照查询规范、错误处理与演进 | 初稿 v0.2 |
| 8 | [D09 部署与运维](docs/D09-deployment-ops.md) | 代码骨架、依赖、本地环境（部分） | 部分 v0.1 |
| — | D06、D07 | 事件与调度详情、衍生分析（Python worker） | 未写 |

### 数据集、实施计划与评审

- [数据集档案](docs/datasets/README.md)：每个数据集一份（首批 4 个：航班、口岸每日人次、各区天气、旅客统计；`hko.regional_weather` 已全链路接入）
- [参考数据档案](docs/reference/README.md)：源站、口岸、气象站
- 实施计划：[P01 采集与原始层](docs/plans/P01-step3-ingest-rawstore.md)（完成）、[P02 天气垂直切片](docs/plans/P02-step4-weather-vertical-slice.md)（完成）、[P03 前端作品集看板](docs/plans/P03-step5-web-dashboard.md)（完成）、[P04 前端作品集打磨](docs/plans/P04-frontend-polish.md)（进行中）
- [R01 首批样本调研](docs/R01-sample-findings.md)：调研原始记录，不回写
- [RV01](docs/reviews/RV01-design-review.md)、[RV02](docs/reviews/RV02-design-review.md)、[RV03](docs/reviews/RV03-design-review.md)：设计评审意见核对与处理记录

### 文档约定

通用设计文档（D00～D09）只写框架和规则；具体数据集的情况写在数据集档案里。接入新数据集 = 新增一份档案 + YAML 配置。详见 D00 §0.1。

## 仓库结构

```
java/       Spring Boot 4.2 + Spring Modulith 模块化单体（catalog / rawstore / ingest / core / process / query）
web/        前端可视化看板（React 19 + TypeScript + Vite 6 + Tailwind CSS v4 + ECharts 6）
contracts/  注册表 YAML 的 JSON Schema
datasets/   源站与数据集注册、字段映射配置 YAML
infra/      本地 Docker Compose（TimescaleDB + PostGIS）与环境变量示例
docs/       设计文档（D00～D09）、实施计划（P01～P04）、数据集档案与评审记录
tools/      一次性脚本（fetch_samples.py：抓取样本）
samples/    样本数据（只有 README 入库）
AGENTS.md   AI 协作规范与工程约束
```

`python/`（分析 worker）将在下一阶段按需加入。

## 数据来源

数据来自 [DATA.GOV.HK](https://data.gov.hk) 及各发布机构，使用须遵守 DATA.GOV.HK 使用条款。
