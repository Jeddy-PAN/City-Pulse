# D09 部署与运维

| 项目 | 内容 |
|---|---|
| 文档编号 | D09 |
| 版本 | v0.2（补齐全栈 Docker Compose、配置与密钥、健康检查、CI 与备份恢复） |
| 日期 | 2026-12-17 |
| 状态 | V1 全节定稿（面向本机与单机 Linux VPS 的 Docker Compose 一键部署） |

---

## 1. 范围

| 节 | 内容 | 状态 |
|---|---|---|
| §2 | 开发环境：公司 HTTPS 代理 | 已定 |
| §3 | 代码骨架与构建 | 已定 |
| §4 | 依赖选型 | 已定 |
| §5 | 本地与单机全栈运行环境（Docker Compose） | 已定（v0.2 升级四服务编排） |
| §6 | 配置、Profile 与密钥边界 | 已定 |
| §7 | 健康检查与可观测性 | 已定（V1 轻量版，监控栈留待上云按需开启） |
| §8 | CI 流水线（GitHub Actions） | 已定 |
| §9 | 备份与恢复（原 D03-Q4） | 已定 |

## 2. 开发环境：公司 HTTPS 代理（Zscaler）

> 从 D02 v0.4 §8.2 迁入：这是运行环境的问题，与数据集无关。

开发机所在网络用 Zscaler 重新签发 HTTPS 证书。2026-12-11 实测：`data.weather.gov.hk` 被放行（证书由香港邮政签发），其余源站都被拦截（签发者为 `Zscaler Intermediate Root CA`）。

| 环境 | 处理 |
|---|---|
| WSL 系统 | Zscaler 根证书（`~/certs/zscaler-root.crt`，从 Windows 受信任根证书导出）复制到 `/usr/local/share/ca-certificates/` 后执行 `update-ca-certificates` |
| 本地 JDK | `keytool -importcert -cacerts -alias zscaler-root -file ~/certs/zscaler-root.crt -storepass changeit -noprompt` |
| Maven | 用的是同一个 JDK 的信任库，导入一次即可；下载依赖失败时先检查这一步 |
| Docker 镜像 | 构建时以 build secret 或挂载方式加入，**证书文件严禁进仓库** |
| 线上 / 家庭网络 | 不需要，`tls_profile: default` |

### 2.1 JDK 与 Maven（2026-12-14 实测）

| 项 | 要求 | 踩过的坑 |
|---|---|---|
| JDK | 必须装**开发包** `openjdk-25-jdk-headless`；`java -version` 显示 25 不代表能编译 | 只装了运行时（jre）时，`javac` 不存在，Maven 报 `release version 25 not supported`（缺 `lib/ct.sym`） |
| 信任库 | Ubuntu 的 JDK 共用 `/etc/ssl/certs/java/cacerts`，由 `update-ca-certificates` 维护，Zscaler 证书加进系统证书库即可 | — |
| Maven | 统一用 Wrapper `./mvnw`，版本固定在 `.mvn/wrapper/maven-wrapper.properties`（3.9.16） | — |
| Docker | macOS 推荐 OrbStack / Docker Desktop；WSL 出现 `/usr/bin/docker: Input/output error` 时执行 `wsl --shutdown` 后重启 Docker Desktop | — |

---

## 3. 代码骨架与构建

### 3.1 架构决定

| 编号 | 决定 | 理由 |
|---|---|---|
| ADR-009 | 构建工具用 **Maven** | 生态通用；单模块项目配置简单 |
| ADR-010 | 数据访问用 **Spring `JdbcClient` + Flyway**，V1 **不用 JPA** | 大量用到 advisory lock、`SKIP LOCKED`、`DISTINCT ON` 与自定义窗口 SQL，SQL 全部可见、依赖最少 |
| — | Java 根包 `hk.citypulse`；Maven `groupId` = `hk.citypulse`，`artifactId` = `city-pulse-app` | 简短，不依赖域名 |
| — | **单个 Maven 模块**，Spring Modulith 按包划分边界 | `ModularityTests` 强制校验跨模块只允许访问 `@NamedInterface("api")` |

### 3.2 仓库结构（当前四栈形态）

```
City-Pulse/
├── java/                       Java 25 + Spring Boot 4.2 + Spring Modulith 2.2（含 Dockerfile）
├── web/                        React 19 + TS 5.8 + Vite 6 + Tailwind v4 + ECharts 6（含 Dockerfile）
├── python/                     Python 3.13 + uv + psycopg 3 衍生分析 worker（含 Dockerfile）
├── datasets/                   Git 管理的注册表与映射 YAML（只读挂载进 app）
├── contracts/catalog/          注册表 JSON Schema（只读挂载进 app）
├── infra/
│   ├── compose.yaml            默认仅起 db；--profile full 一键拉起四服务全栈
│   ├── .env.example            环境变量模板（infra/.env 不入库）
│   ├── nginx.conf              web 容器反向代理与安全收敛配置
│   └── scripts/backup.sh       PG 逻辑备份 + 原始层 data/ 归档脚本
├── .github/workflows/ci.yml    Java / Web / Python / Docker Build 并行 CI
├── data/                       原始层 BlobStore 根目录（不入库，读写挂载进 app）
└── docs/                       设计文档 D00～D09、实施计划 P01～P06
```

---

## 4. 依赖选型

版本一律由 **Spring Boot 4.2.0 BOM** 和 **Spring Modulith 2.2.0 BOM** 管理；BOM 之外的依赖在 `java/pom.xml` 的 `<properties>` 里集中声明。

| 层 | 核心依赖与版本 | 说明 |
|---|---|---|
| Java 运行时与框架 | JDK 25（Temurin）、Spring Boot 4.2.0、Spring Modulith 2.2.0 | `spring-boot-starter-webmvc`、`spring-boot-starter-jdbc`、`spring-boot-starter-flyway`、`spring-boot-starter-actuator` |
| 序列化与校验 | Jackson 3（`tools.jackson.*`）、`com.networknt:json-schema-validator`、`com.github.luben:zstd-jni` | Boot 4 默认 Jackson 3 |
| 测试 | JUnit 5、`spring-modulith-starter-test`、Testcontainers 2.0.x（`testcontainers-postgresql`） | 与运行态同镜像 `timescale/timescaledb-ha:pg17` |
| 前端 | React 19、TypeScript 5.8、Vite 6、Tailwind CSS v4、ECharts 6（`echarts/core` 按需加载） | 生产产物由 Nginx 静态托管 |
| Python 分析层 | Python 3.13、`uv`、`psycopg[binary]`（psycopg 3）、`numpy`、`pydantic-settings`、`pytest` | 只读 `core.*`、只写 `mart.*`，零 DDL |

---

## 5. 本地与单机全栈运行环境（Docker Compose）

[infra/compose.yaml](../infra/compose.yaml) 同时支持两种模式，互不干扰：

1. **开发模式（默认，仅启动数据库）**：
   ```bash
   cp infra/.env.example infra/.env
   docker compose -f infra/compose.yaml up -d db
   ```
   Java（`./mvnw spring-boot:run -Dspring-boot.run.profiles=local`）、Web（`npm run dev`）和 Python（`uv run citypulse-analytics run --window 7d`）在本机直接运行，便于断点调试与热重载。

2. **全栈容器模式（`--profile full`，本机演示或单机 Linux VPS 部署）**：
   ```bash
   cp infra/.env.example infra/.env
   docker compose -f infra/compose.yaml --profile full up -d --build
   ```

### 5.1 四服务拓扑

| 服务 | 镜像 / 构建 | 暴露端口 | 卷挂载 | 启动依赖与健康检查 |
|---|---|---|---|---|
| `db` | `timescale/timescaledb-ha:pg17` | `5432`（可按需改为仅监听 `127.0.0.1`） | `db-data:/home/postgres/pgdata` | `pg_isready -U citypulse -d citypulse` |
| `app` | `java/Dockerfile`（Temurin 25 多阶段构建，非 root） | 仅容器网 `8080`（不直曝公网） | `../datasets:/app/datasets:ro`、`../contracts/catalog:/app/contracts/catalog:ro`、`../data:/data` | `depends_on: db (service_healthy)`；探测本机 `8080` 端口 `/actuator/health` |
| `web` | `web/Dockerfile`（Node 22 构建 → `nginx:1.27-alpine`） | `${CITYPULSE_WEB_PORT:-8088}:80` | —（构建时打入 `dist/` 与 `infra/nginx.conf`） | `depends_on: app (service_healthy)`；探测本机 `80` 端口 `/healthz` |
| `analytics` | `python/Dockerfile`（`python:3.13-slim` + `uv`，非 root） | 无 | — | `depends_on: app (service_healthy)`（确保 Flyway `V7__mart.sql` 已就绪）；常驻定时循环 |

### 5.2 Python `analytics` 常驻定时与手动覆盖
- 默认启动后先执行一轮 `citypulse-analytics run --window ${ANALYTICS_WINDOW:-7d}`，随后按 `${ANALYTICS_INTERVAL_SECONDS:-1800}`（默认 30 分钟）休眠循环，支持 `SIGTERM`/`SIGINT` 优雅退出。
- 单轮分析失败时打印错误日志但**不崩溃退出循环**，下一周期自动重试（同时在 `mart.analysis_run` 中落盘 `failed` 审计记录）。
- 需要手动重算或查看运行历史时，可直接覆盖命令执行一次性任务：
  ```bash
  docker compose -f infra/compose.yaml --profile full run --rm analytics citypulse-analytics run --window 30d
  docker compose -f infra/compose.yaml --profile full run --rm analytics citypulse-analytics list-runs
  ```

### 5.3 Nginx 反向代理收敛（[infra/nginx.conf](../infra/nginx.conf)）
- `/api/` 转发至容器内网 `app:8080`，透传 `Host` 与 `X-Forwarded-*`。
- `/admin/` 与 `/actuator/` 在 Nginx 层显式返回 `404`，确保运维与监控端点永不从前端入口泄露。
- 静态资源（`/assets/`）开启长缓存与 gzip，`index.html` 禁用强缓存并做 `try_files $uri $uri/ /index.html` SPA 回退。

---

## 6. 配置、Profile 与密钥边界

| Profile | 适用场景 | 关键行为 |
|---|---|---|
| 默认（[application.yaml](../java/src/main/resources/application.yaml)） | 单测 / Testcontainers | `ingest.enabled=false`、`admin-api=false` |
| `local`（[application-local.yaml](../java/src/main/resources/application-local.yaml)） | 本机开发 | 导入 `../infra/.env`，连接 `localhost:5432`，开启 `ingest.enabled=true` 与 `/admin/*` |
| `docker`（[application-docker.yaml](../java/src/main/resources/application-docker.yaml)） | 容器 / 单机部署 | 连接 `db:5432`，读取 `/app/datasets`、`/app/contracts/catalog`、`/data`，开启 `ingest.enabled=true`，**强制锁定 `admin-api=false`** |

### 密钥与敏感配置红线
1. 所有密码与环境参数仅存放在 `infra/.env`（已在 `.gitignore`），仓库只提交示例文件 [infra/.env.example](../infra/.env.example)。
2. 数据库凭据通过 `POSTGRES_PASSWORD` / `SPRING_DATASOURCE_PASSWORD` / `CITYPULSE_DB_PASSWORD` 独立环境变量注入，不拼入命令行参数或日志。
3. 所有容器统一设置 `TZ=Asia/Hong_Kong`（日志时间戳可读），但数据库 `timestamptz` 绑定仍严格遵循应用层 UTC `OffsetDateTime` 约定。

---

## 7. 健康检查与可观测性

- **V1 务实基线**：
  - 全链路容器 `healthcheck`：`db`（`pg_isready`）→ `app`（`/actuator/health`）→ `web`（`/healthz`）；
  - Java 侧已内置 `spring-boot-starter-actuator` + `micrometer-registry-prometheus`，在容器内网 `app:8080/actuator/prometheus` 暴露 JVM、HTTP 延迟、数据源连接池等指标；
  - 采集任务与分析作业的业务状态分别可查数据库 `ops.fetch_log`、`ops.ingest_watermark` 与 `mart.analysis_run`（也可通过 `GET /api/v1/analytics/runs` 查看最近分析状态）。
- **后续上云演进（V2）**：当迁移到长期公网 VPS 时，再以独立 `--profile monitoring` 引入 Prometheus + Grafana，并配置采集失败率、水位线停滞与 `analysis_run.status = 'failed'` 的告警规则。

---

## 8. CI 流水线（GitHub Actions）

[.github/workflows/ci.yml](../.github/workflows/ci.yml) 在每次 `push` 到 `main` 或发起 Pull Request 时触发，包含 4 个任务：

| Job | 环境与缓存 | 核心命令 | 目的 |
|---|---|---|---|
| `java` | Temurin JDK 25 + Maven `~/.m2` 缓存 | `cd java && ./mvnw -B verify` | 全量编译、单测、Spring Modulith 模块边界校验、Testcontainers PG17 集成测试 |
| `web` | Node 22 + npm 缓存 | `cd web && npm ci && npm run build` | TypeScript 严格类型检查（`tsc --noEmit`）+ Vite 生产打包 |
| `python` | `astral-sh/setup-uv` + Python 3.13 + uv 缓存 | `cd python && uv sync --frozen && uv run pytest` | 依赖锁一致性 + 分析器单测全绿 |
| `docker-build` | `docker/setup-buildx-action` + GHA layer 缓存 | 构建 `java/Dockerfile`、`web/Dockerfile`、`python/Dockerfile` | 校验三个镜像均可无错构建（`push: false`，不推远端仓库） |

---

## 9. 备份与恢复（原 D03-Q4）

基于「原始层不可再生、核心层可重放、衍生层可重算」的分层设计，备份成本极低：

| 数据层 | 所在位置 | 是否必须备份 | 备份方式 |
|---|---|---|---|
| **原始层（Raw）** | 宿主机 `data/`（zstd 日包） | **必须** | 增量同步或打包归档（历史日包不可再生） |
| **数据库（`catalog`/`raw`/`ops`/`core`）** | PostgreSQL `citypulse` | **必须** | `pg_dump -Fc`（自定义压缩格式，支持按 schema/表选择性恢复） |
| **衍生层（`mart.*`）** | PostgreSQL `mart` schema | 可不单独备 | 随时可通过 `citypulse-analytics run` 从 `core.*` 幂等重算 |

### 9.1 一键备份脚本（[infra/scripts/backup.sh](../infra/scripts/backup.sh)）
- 通过 `docker compose -f infra/compose.yaml exec -T db pg_dump -U citypulse -d citypulse -Fc` 导出 `citypulse.dump`；
- 将 `data/` 打包为 `raw-data.tar.gz`（若目录存在）；
- 默认输出到 gitignored 的 `backups/<YYYYMMDD-HHMMSS>/`，并自动清理超出保留份数（默认 `KEEP_BACKUPS=7`）的旧归档。

### 9.2 恢复步骤
1. 启动全新数据库：`docker compose -f infra/compose.yaml up -d db`；
2. 恢复数据库：
   ```bash
   docker compose -f infra/compose.yaml exec -T db \
     pg_restore -U citypulse -d citypulse --clean --if-exists < backups/<timestamp>/citypulse.dump
   ```
3. 恢复原始层文件：`tar -xzf backups/<timestamp>/raw-data.tar.gz -C .`；
4. 若需重算衍生层：`docker compose -f infra/compose.yaml --profile full run --rm analytics citypulse-analytics run --window 7d`。

---

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.0 | 2026-12-11 | 存根；§2 从 D02 v0.4 §8.2 迁入 |
| v0.1 | 2026-12-11 | 新增 §3 代码骨架、§4 依赖选型、§5 本地运行环境草案 |
| v0.2 | 2026-12-17 | 升级 §5 为四服务全栈 Compose（`db`/`app`/`web`/`analytics` 常驻定时），补齐 §6 配置密钥、§7 健康检查、§8 GitHub Actions CI、§9 备份与恢复 |
