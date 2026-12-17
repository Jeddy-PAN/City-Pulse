# AGENTS.md — City Pulse 工程协作指南

本仓库是 **City Pulse（香港城市脉搏）**，将 DATA.GOV.HK 开放数据汇聚到统一时间轴与空间/实体维度上。所有参与本项目的 AI Agent（Gemini App、Antigravity 等）在动手改代码或写文档前，必须先遵守以下约定。

## 1. 上手必读顺序

1. 先读 **`docs/SYNC_STATE.md`**，确认当前阶段、最新 Commit、已知卡点和本轮交接任务单。
2. 再读当前阶段实施计划（当前为 **`docs/plans/P02-step4-weather-vertical-slice.md`**）。
3. 涉及总体边界或既有模块规则时，查阅 `docs/D00-architecture-overview.md` 及对应分册（`D01`～`D03`、`D09`）与数据集档案（`docs/datasets/*.md`）。

## 2. 技术栈与版本红线

- **运行时与框架**：Java 25 LTS、Spring Boot 4.2.0、Spring Modulith 2.2.0、Maven Wrapper（`java/mvnw`，禁止要求全局安装 Maven）。
- **数据库**：PostgreSQL 17（`timescale/timescaledb-ha:pg17`，含 TimescaleDB 与 PostGIS），迁移统一由 Flyway 管理（`java/src/main/resources/db/migration/`）。
- **Boot 4 / 新版本易错点**：
  - **Jackson 3**：包名是 `tools.jackson.*`（如 `tools.jackson.databind.json.JsonMapper`、`tools.jackson.core.type.TypeReference`），**不要**引入或引用 `com.fasterxml.jackson.*`。
  - **Testcontainers 2**：使用 `org.testcontainers.postgresql.PostgreSQLContainer`（非泛型），测试基类复用 `hk.citypulse.TestcontainersConfiguration`。
  - **Flyway Starter**：使用 `spring-boot-starter-flyway`（已在 `pom.xml` 配置）。
- **克制引入依赖**：V1 **不引入** JPA、Redis、Kafka、MinIO、ShedLock 库、Spring Batch。新增第三方依赖前必须先确认确实必要。

## 3. 架构与编码硬约束

1. **Spring Modulith 模块边界（CI / `ModularityTests` 强制校验）**
   - 顶层模块：`shared`、`catalog`、`rawstore`、`ingest`、`core`、`process`、`query`。
   - 每个模块根目录用 `@ApplicationModule(displayName = ..., allowedDependencies = ...)` 显式声明依赖；对外只暴露 `@NamedInterface("api")` 子包，其余实现全部放在 `internal` 子包。
   - **禁止跨模块直接访问对方的数据库 schema**，也不建跨 schema 物理外键（溯源字段如 `source_file_id` 保持逻辑关联）。
2. **数据访问规范**
   - 统一用 Spring `JdbcClient` / `JdbcTemplate`，不使用 JPA。
   - PostgreSQL `timestamptz` 写入统一用 `OffsetDateTime.ofInstant(instant, ZoneOffset.UTC)` 绑定，读取用 `rs.getObject(col, OffsetDateTime.class).toInstant()`。
   - `jsonb` 参数用 `cast(:x as jsonb)` 或 `cast(? as jsonb)`。
   - 并发批量 upsert 维度表或共享行时，必须按主键确定性排序（如 `TreeMap`），避免 PostgreSQL 行锁死锁。
3. **时间与数据质量规范**
   - 业务默认时区为 `Asia/Hong_Kong`（复用 `hk.citypulse.shared.time.Hkt.ZONE`）。
   - 时间窗口查询统一采用半开区间 `[from, to)`。
   - 数值观测拒绝 `NaN` / `Infinity`（`Double.isFinite`）；原始文件中的缺测标记（如 `N/A`、空串）必须跳过，**严禁转为 0**。
   - 仅处理主变体（`primary: true`），跳过 `tc` / `labels_only` 非主变体。

## 4. 本地运行与验证命令

```bash
# 1. 启动本地数据库（首次需 cp infra/.env.example infra/.env）
docker compose -f infra/compose.yaml up -d db

# 2. 全量验证（编译 + 单测 + Modulith 边界检查 + Testcontainers 集成测试）
cd java && ./mvnw verify

# 3. 本地启动（开启调度与 /admin/* 本地运维接口）
cd java && ./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

> 验收标准：`./mvnw verify` 必须 0 failed；如环境支持 Docker，集成测试必须实际执行通过而非跳过。

## 5. 文档与交接规范

- **双端分工**：
  - **Gemini App**：架构/设计文档、Spec 拆解、静态 Code Review、简单/静态且不受沙箱限制的编码与重复劳动（YAML 配置、JSON Schema、SQL 迁移、简单值对象/接口/Controller、文档回写、基于已知日志的定点修 Bug）。
  - **Antigravity App**：多模块复杂开发、环境/容器启动、编译、`./mvnw verify` 测试与终端深度排错、打包与冒烟验证。
- **文档分层（`D00 §0.1`）**：通用设计（`D00`～`D09`）只写通用框架规则；单数据集细节写进 `docs/datasets/<id>.md`；阶段编码拆分写进 `docs/plans/Pxx-*.md`；调研/评审记录（`R0x`、`RVxx`）存档不回写。
- **交接必做**：每轮任务结束前，直接**覆盖更新** `docs/SYNC_STATE.md` 的第 3、4、5 节（只保留当前快照，不写流水账）。
- **Git 规范**：`AGENTS.md` 正常入库，`docs/SYNC_STATE.md` 仅本地维护（已加入 `.gitignore`）；除非用户明确要求，否则不要自行执行 `git commit` / `git push`；不把 `.env`、证书、大样本、`data/` 或 `*.log` 提交入库。
