# City Pulse 香港城市脉搏

把 DATA.GOV.HK 及相关政府开放数据汇聚到**同一条时间轴和同一套空间单位**上，用于数据可视化、跨数据集关联分析，以及观察城市节奏和异常。

> 个人学习 / 作品集项目，已按可部署单机工程标准演进至全栈容器化与 CI 闭环。

**当前阶段：已完成后端天气全链路、前端 4 视角看板（全港对比 / 全港地图 / 单站脉搏 / 城市洞察）、Python 衍生分析层（热岛指数 UHI / 异常检测 / HKT 日度汇总）以及全栈 Docker Compose 一键部署与 GitHub Actions CI（见 [P06](docs/plans/P06-step7-deployment-ci.md)）。**

## 技术栈

- **后端（`java/`）**：Java 25 · Spring Boot 4.2 · Spring Modulith 2.2（模块化单体）· Maven Wrapper · `JdbcClient` + Flyway · PostgreSQL 17（TimescaleDB + PostGIS）· Jackson 3 · Testcontainers 2
- **前端（`web/`）**：React 19 · TypeScript 5.8 · Vite 6 · Tailwind CSS v4 · ECharts 6（`echarts/core` 按需加载）· Nginx 静态托管与反向代理
- **分析层（`python/`）**：Python 3.13 · `uv` · `psycopg 3` · `numpy` · `pydantic-settings` · `pytest`（只读 `core.*`、只写 `mart.*`，零 DDL）
- **部署与质量保障**：Docker Compose（开发模式 / `--profile full` 全栈四服务）· GitHub Actions CI（Java + Web + Python + Docker Build）· PostgreSQL + 原始层一键备份脚本

决策记录见 `docs/D00-architecture-overview.md` §13。

## 快速启动

### 方式一：全栈 Docker Compose 一键部署（推荐用于演示或单机运行）

```bash
# 1. 复制环境变量模板并按需修改密码与端口
cp infra/.env.example infra/.env

# 2. 一键构建并启动 db + app + web + analytics（常驻每 30 分钟自动刷新 mart.*）
docker compose -f infra/compose.yaml --profile full up -d --build

# 访问统一入口（默认端口 8088，可在 infra/.env 通过 CITYPULSE_WEB_PORT 调整）
# 浏览器打开 localhost:8088
```

常用运维命令：

```bash
# 查看全栈容器健康状态
docker compose -f infra/compose.yaml --profile full ps

# 手动触发一次指定窗口的衍生分析或查看运行历史
docker compose -f infra/compose.yaml --profile full run --rm analytics citypulse-analytics run --window 30d
docker compose -f infra/compose.yaml --profile full run --rm analytics citypulse-analytics list-runs

# 一键备份数据库（pg_dump -Fc）与原始层（data/）至 backups/<timestamp>/
bash infra/scripts/backup.sh
```

### 方式二：本地开发模式（仅数据库跑容器，应用本机直跑）

```bash
# 1. 启动本地 PostgreSQL (TimescaleDB + PostGIS)
cp infra/.env.example infra/.env
docker compose -f infra/compose.yaml up -d db

# 2. 启动 Java 后端（local profile，默认监听 8080，含 /admin/* 运维接口）
cd java && ./mvnw spring-boot:run -Dspring-boot.run.profiles=local

# 3. 启动前端开发服务器（默认监听 5173，自动将 /api 代理到 8080）
cd web && npm install && npm run dev

# 4. 手动运行 Python 衍生分析层
cd python && uv run citypulse-analytics run --window 7d
```

全量验证命令：
- 后端：`cd java && ./mvnw verify`（含 `ModularityTests` 与 Testcontainers PG17 集成测试）
- 前端：`cd web && npm run build`（含 `tsc --noEmit`）
- Python：`cd python && uv run pytest`

## 文档

### 阅读顺序

| 顺序 | 文档 | 内容 | 状态 |
|---|---|---|---|
| 1 | [D00 总体架构](docs/D00-architecture-overview.md) | 目标、原则、分层、核心概念、ADR、文档分层约定（§0） | v0.13 |
| 2 | [D01 数据集注册表](docs/D01-dataset-registry.md) | catalog 概念模型、四个分类维度、schema 版本、配置骨架、参考数据规则 | v0.9 |
| 3 | [D02 采集层](docs/D02-ingestion.md) | Connector、任务模型、变化判断、按发布方式的采集策略、结果分类与重试、存档补数 | v0.11 |
| 4 | [D03 原始层](docs/D03-raw-layer.md) | 版本时间线与去重、清单表、存档包、BlobStore、一致性与保留 | v0.6 |
| 5 | [D04 处理层](docs/D04-processing.md) | 解码器、映射配置模型、缺测与质量规则、状态表、事件消费与事务隔离 | v0.1 |
| 6 | [D05 统一数据模型](docs/D05-data-model.md) | `core` 维度表、TimescaleDB 超表 `observation`、并发防死锁与幂等写入 | v0.1 |
| 7 | [D07 衍生分析层](docs/D07-analytics.md) | `mart.*` 表模型、热岛指数（UHI）、空间 MAD 与短时突变检测、HKT 日度汇总 | v0.1 |
| 8 | [D08 服务层 API](docs/D08-query-api.md) | `/api/v1` 目录、时序、最新快照与 `/api/v1/analytics/*` 只读接口规范 | v0.3 |
| 9 | [D09 部署与运维](docs/D09-deployment-ops.md) | 四服务全栈 Compose、Profile 与密钥边界、健康检查、GitHub Actions CI、备份与恢复 | v0.2 |

### 数据集、实施计划与评审

- [数据集档案](docs/datasets/README.md)：每个数据集一份（首批 4 个：航班、口岸每日人次、各区天气、旅客统计；`hko.regional_weather` 已全链路接入）
- [参考数据档案](docs/reference/README.md)：源站、口岸、气象站（含 65 个天文台官方气象站 WGS84 坐标参考表）
- 实施计划：[P01 采集与原始层](docs/plans/P01-step3-ingest-rawstore.md) · [P02 天气垂直切片](docs/plans/P02-step4-weather-vertical-slice.md) · [P03 前端看板](docs/plans/P03-step5-web-dashboard.md) · [P04 前端打磨](docs/plans/P04-frontend-polish.md) · [P04-b 全港站点地图](docs/plans/P04b-station-map-view.md) · [P05 Python 分析层与洞察视图](docs/plans/P05-step6-python-analytics.md) · [P06 全栈部署与 CI](docs/plans/P06-step7-deployment-ci.md)
- [R01 首批样本调研](docs/R01-sample-findings.md) · [RV01](docs/reviews/RV01-design-review.md) · [RV02](docs/reviews/RV02-design-review.md) · [RV03](docs/reviews/RV03-design-review.md)

## 仓库结构

```
java/                  Spring Boot 4.2 + Spring Modulith 模块化单体 + Dockerfile
web/                   React 19 + TypeScript + Vite + Tailwind + ECharts 看板 + Dockerfile
python/                Python 3.13 + uv 衍生分析 worker + 常驻定时 Dockerfile
contracts/             注册表 YAML 的 JSON Schema
datasets/              源站与数据集注册、字段映射配置 YAML
infra/                 Docker Compose、Nginx 反代配置、.env.example 与 backup.sh
.github/workflows/     GitHub Actions CI（Java / Web / Python / Docker Build）
docs/                  设计文档（D00～D09）、实施计划（P01～P06）、数据集档案与评审记录
tools/                 一次性脚本（fetch_samples.py：抓取样本）
samples/               样本数据（仅 README 入库）
AGENTS.md              AI 协作规范与工程约束
```

## 数据来源

数据来自 [DATA.GOV.HK](https://data.gov.hk) 及各发布机构（香港天文台 HKO 等），使用须遵守 DATA.GOV.HK 使用条款。
