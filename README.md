# City Pulse 香港城市脉搏

把 DATA.GOV.HK 及相关政府开放数据汇聚到**同一条时间轴和同一套空间单位**上，用于数据可视化、跨数据集关联分析，以及观察城市节奏和异常。

> 个人学习 / 作品集项目，目标是逐步演进成可部署的工程项目。

**当前阶段：编码第 3 步（采集层 + 原始层），计划见 [P01](docs/plans/P01-step3-ingest-rawstore.md)。**

## 技术栈（已定）

Java 25 · Spring Boot 4.x · Spring Modulith（模块化单体）· Maven · JdbcClient + Flyway · PostgreSQL + TimescaleDB + PostGIS · Python 分析 worker。决策记录见 `docs/D00-architecture-overview.md` §13。

## 文档

### 阅读顺序

| 顺序 | 文档 | 内容 | 状态 |
|---|---|---|---|
| 1 | [D00 总体架构](docs/D00-architecture-overview.md) | 目标、原则、分层、核心概念、ADR、文档分层约定（§0） | 草案 |
| 2 | [D01 数据集注册表](docs/D01-dataset-registry.md) | catalog 概念模型、四个分类维度、schema 版本、配置骨架、参考数据规则 | 初稿 |
| 3 | [D02 采集层](docs/D02-ingestion.md) | Connector、任务模型、变化判断、按发布方式的采集策略、结果分类与重试、存档补数 | 初稿 |
| 4 | [D03 原始层](docs/D03-raw-layer.md) | 版本时间线与去重、清单表、存档包、BlobStore、一致性与保留 | 初稿 |
| 5 | [D09 部署与运维](docs/D09-deployment-ops.md) | 代码骨架、依赖、本地环境（部分） | 部分 |
| — | D04～D08 | 处理层、数据模型、事件与调度、衍生分析、服务层 | 未写 |

### 数据集与参考数据

- [数据集档案](docs/datasets/README.md)：每个数据集一份（首批 4 个：航班、口岸每日人次、各区天气、旅客统计）
- [参考数据档案](docs/reference/README.md)：源站、口岸、气象站
- [R01 首批样本调研](docs/R01-sample-findings.md)：调研原始记录，不回写
- [RV01 设计评审](docs/reviews/RV01-design-review.md)、[RV02 复审](docs/reviews/RV02-design-review.md)：外部评审意见的逐条核对与处理结果

### 文档约定

通用设计文档（D00～D09）只写框架和规则；具体数据集的情况写在数据集档案里。接入新数据集 = 新增一份档案 + YAML 配置。详见 D00 §0.1。

## 仓库结构

```
docs/       设计文档
tools/      一次性脚本（fetch_samples.py：抓取样本）
samples/    样本数据（只有 README 入库）
```

`java/`、`python/`、`contracts/`、`datasets/`、`infra/` 将在编码阶段加入（D00 §13.2）。

## 数据来源

数据来自 [DATA.GOV.HK](https://data.gov.hk) 及各发布机构，使用须遵守 DATA.GOV.HK 使用条款。
