# D09 部署与运维

| 项目 | 内容 |
|---|---|
| 文档编号 | D09 |
| 版本 | v0.1（部分） |
| 日期 | 2026-12-11 |
| 状态 | §1～§4 已定（代码骨架、依赖、本地环境）；§5 起待写 |

---

## 1. 范围

| 节 | 内容 | 状态 |
|---|---|---|
| §2 | 开发环境：公司 HTTPS 代理 | 已定 |
| §3 | 代码骨架与构建 | 已定 |
| §4 | 依赖选型 | 已定 |
| §5 | 本地运行环境（Docker Compose） | 已定（V1） |
| §6 | 配置与密钥 | 待写 |
| §7 | 监控与告警 | 待写 |
| §8 | CI/CD | 待写 |
| §9 | 备份（原 D03-Q4） | 待写 |

## 2. 开发环境：公司 HTTPS 代理（Zscaler）

> 从 D02 v0.4 §8.2 迁入：这是运行环境的问题，与数据集无关。

开发机所在网络用 Zscaler 重新签发 HTTPS 证书。2026-12-11 实测：data.weather.gov.hk 被放行（证书由香港邮政签发），其余源站都被拦截（签发者为 `Zscaler Intermediate Root CA`）。

| 环境 | 处理 |
|---|---|
| WSL 系统 | Zscaler 根证书（`~/certs/zscaler-root.crt`，从 Windows 受信任根证书导出）复制到 `/usr/local/share/ca-certificates/` 后执行 `update-ca-certificates` |
| 本地 JDK | `keytool -importcert -cacerts -alias zscaler-root -file ~/certs/zscaler-root.crt -storepass changeit -noprompt` |
| Maven | 用的是同一个 JDK 的信任库，导入一次即可；下载依赖失败时先检查这一步 |
| Docker 镜像 | 构建时以 build secret 或挂载方式加入，**证书文件不进仓库** |
| 线上 / 家庭网络 | 不需要，`tls_profile: default` |

排查工具：`python3 tools/fetch_samples.py diag` 打印每个源站的证书签发者。采集层对应的规则见 D02 §8。

### 2.1 JDK 与 Maven（2026-12-14 实测）

| 项 | 要求 | 踩过的坑 |
|---|---|---|
| JDK | 必须装**开发包** `openjdk-25-jdk-headless`；`java -version` 显示 25 不代表能编译 | 只装了运行时（jre）时，`javac` 不存在，Maven 报 `release version 25 not supported`（缺 `lib/ct.sym`） |
| 信任库 | Ubuntu 的 JDK 共用 `/etc/ssl/certs/java/cacerts`，由 `update-ca-certificates` 维护，Zscaler 证书加进系统证书库即可；不要用 `keytool` 手动改这个文件 | — |
| Maven | 统一用 Wrapper `./mvnw`，版本固定在 `.mvn/wrapper/maven-wrapper.properties`（当前 3.9.16） | 生成 Wrapper 时用的 apt Maven 3.8.7 在 Java 25 上会打印 jansi 的 restricted method 警告，不影响构建 |
| Docker | 用 Docker Desktop 的 WSL integration；出现 `/usr/bin/docker: Input/output error` 时 `wsl --shutdown` 后重启 Docker Desktop | — |

> 上面"本地 JDK 用 keytool 导入"一行只适用于自己下载的 JDK（如 Temurin 压缩包）；用 Ubuntu apt 装的 JDK 按本节处理。

---

## 3. 代码骨架与构建

### 3.1 决定

| 编号 | 决定 | 理由 |
|---|---|---|
| ADR-009 | 构建工具用 **Maven** | 香港 / 内地 Java 岗位最常见；单模块项目配置简单 |
| ADR-010 | 数据访问用 **Spring `JdbcClient` + Flyway**，V1 **不用 JPA** | D03 大量用到 advisory lock、`SKIP LOCKED`、按时间找前后版本等 SQL，JPA 反而绕；SQL 全部可见、依赖最少；需要类型安全时再加 jOOQ |
| — | Java 根包 `hk.citypulse`；Maven `groupId` = `hk.citypulse`，`artifactId` = `city-pulse-app` | 简短，不依赖域名 |
| — | **单个 Maven 模块**，Modulith 模块按包划分 | Modulith 按包识别边界，拆 Maven 子模块不增加约束力，只增加构建配置 |

### 3.2 Java 目录

```
java/
├── pom.xml
├── mvnw, mvnw.cmd, .mvn/            Maven Wrapper（固定 Maven 版本）
└── src/
    ├── main/java/hk/citypulse/
    │   ├── CityPulseApplication.java
    │   ├── shared/                  通用类型：Grain、各种 ID、时间工具（HKT）
    │   ├── catalog/
    │   │   ├── api/                 CatalogQuery、ResourceConfig 等（@NamedInterface）
    │   │   └── internal/            YAML 加载、JSON Schema 校验、catalog.* 表访问
    │   ├── ingest/
    │   │   ├── api/
    │   │   └── internal/            schedule / executor / connector / http / validate / archive
    │   ├── rawstore/
    │   │   ├── api/                 RawStore、RawContent、事件类型
    │   │   └── internal/            blob / layout / codec / timeline / bundle / manifest / maintenance
    │   └── （process、core、query：第二段再加）
    ├── main/resources/
    │   ├── application.yaml          通用配置
    │   ├── application-local.yaml    本机：./data、本地 PG、tls_profile
    │   └── db/migration/
    │       ├── V0__extensions.sql    timescaledb、postgis
    │       ├── V1__catalog.sql
    │       ├── V2__raw.sql
    │       └── V3__ops.sql           fetch_task、fetch_log、ingest_watermark、shedlock
    └── test/
        ├── java/hk/citypulse/
        │   └── ModularityTests.java  ApplicationModules.verify() + 生成模块图
        └── resources/fixtures/       从 samples/ 截取的小样本（解析回归测试用）
```

规则：
- 每个模块下 `api` 子包用 `@NamedInterface` 对外暴露，其余子包为内部实现；跨模块引用内部包会让 `ModularityTests` 失败；
- 每个模块只访问自己 schema 的表（D00 §5.4）；Flyway 脚本按 schema 分文件；
- 测试样本只放截取后的小文件（KB 级），完整样本仍在不入库的 `samples/`（D00 §13.2）。

### 3.3 仓库其余部分（第一段需要的）

```
contracts/
├── catalog/        注册表 YAML 的 JSON Schema（D01 §7.2 字段约束表，D01-Q5）
└── events/         RawFileLanded、RawBundleLanded、RawFileQuarantined（D03 §7）
datasets/
├── sources.yaml
└── hko.regional_weather/    第一段只放这一个数据集（docs/datasets/hko.regional_weather.md §8）
infra/
└── compose.yaml
python/             第二段（analytics-worker）
```

### 3.4 常用命令

```bash
cd java
./mvnw verify                                   # 编译 + 单元测试 + 模块边界测试 + Testcontainers 集成测试
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
docker compose -f ../infra/compose.yaml up -d db   # 只起数据库，应用在 IDE / 命令行里跑
```

---

## 4. 依赖选型

版本一律由 **Spring Boot BOM** 和 **Spring Modulith BOM** 管理；BOM 之外的依赖在 `pom.xml` 的 `<properties>` 里集中写版本。初始化时用 start.spring.io 上当时最新的 Boot 4.x 补丁版本（2026-12 时 4.1 已发布）。

| 用途 | 依赖 | 备注 |
|---|---|---|
| 运行时 | JDK 25（Temurin） | ADR-007 |
| 框架 | Spring Boot 4.x、Spring Modulith 2.x | ADR-002 / 007 |
| Web / HTTP 客户端 | `spring-boot-starter-web`；`RestClient`，底层 JDK HttpClient | 原 D02-Q4 定稿；不引入第三方 HTTP 库 |
| 数据访问 | `spring-boot-starter-jdbc`（`JdbcClient`）、PostgreSQL JDBC 驱动 | ADR-010 |
| 数据库迁移 | `flyway-core` + `flyway-database-postgresql` | |
| 事件 | `spring-modulith-starter-jdbc`（事件发布注册表） | ADR-003 |
| YAML / JSON | Jackson（含 `jackson-dataformat-yaml`） | Boot 自带 |
| JSON Schema 校验 | `com.networknt:json-schema-validator` | catalog 启动校验、CI 校验 |
| 压缩 | `com.github.luben:zstd-jni` | D03 §8.3 |
| 定时任务锁 | `shedlock-spring` + `shedlock-provider-jdbc-template` | D02 §10 |
| 补数作业 | `spring-boot-starter-batch` | **第一段不引入**，先手写"最近一天"的补齐 |
| 可观测性 | `spring-boot-starter-actuator` + Micrometer Prometheus | 指标先暴露，Prometheus / Grafana 后加 |
| 测试 | JUnit 5、`spring-modulith-starter-test`、Testcontainers（PostgreSQL 模块，镜像同 §5） | 测试与运行时用同一种数据库 |

Python（第二段）：`uv` + `pyproject.toml`，数据库驱动 psycopg 3。

### 4.1 骨架实际采用的版本（2026-12-14，Maven Central 核对）

| 依赖 | 版本 / 构件 | 说明 |
|---|---|---|
| Spring Boot | 4.2.0 | 2026-11-19 发布；Boot 4 的 starter 拆分更细，Flyway 要用 `spring-boot-starter-flyway`，Web 用 `spring-boot-starter-webmvc` |
| Spring Modulith | 2.2.0 | 与 Boot 4.2 同日发布、配套 |
| Testcontainers | 2.0.x（Boot BOM 管理） | 构件 `testcontainers-postgresql`，类 `org.testcontainers.postgresql.PostgreSQLContainer`（2.x 新包名，非泛型） |
| Jackson | 3.x（`tools.jackson`，Boot BOM 管理） | 第 2 步加 YAML 支持时用 `tools.jackson.dataformat:jackson-dataformat-yaml` |
| ShedLock / zstd-jni / networknt | 第 2、3 步用到时再加 | 不由 Boot 管理，版本写在 `<properties>` |

- Modulith 事件发布表 V1 暂用 `spring.modulith.events.jdbc.schema-initialization.enabled=true` 自建；以后改由 Flyway 管理；
- 集成测试在没有 Docker 时自动跳过，`ModularityTests` 不需要 Docker。

---

## 5. 本地运行环境（V1）

```yaml
# infra/compose.yaml（草案）
services:
  db:
    image: timescale/timescaledb-ha:pg17      # 自带 TimescaleDB + PostGIS；具体标签初始化时固定
    environment:
      POSTGRES_DB: citypulse
      POSTGRES_USER: citypulse
      POSTGRES_PASSWORD: ${DB_PASSWORD}       # 来自 .env，不入库
    ports: ["5432:5432"]
    volumes: ["db-data:/home/postgres/pgdata"]
  app:                                         # 第一段可以先不在容器里跑
    build: ../java
    profiles: ["full"]
    environment:
      SPRING_PROFILES_ACTIVE: local
      CITYPULSE_RAWSTORE_LOCAL_FS_ROOT: /data
    volumes: ["../data:/data"]
volumes:
  db-data:
```

- `timescale/timescaledb-ha` 镜像含部分 Timescale 自有许可组件，个人自建使用没有问题；
- 原始层根目录 `./data`（ADR-004、D03 §8），已在 `.gitignore`；
- 数据库扩展（`timescaledb`、`postgis`）由 Flyway 的 `V0__extensions.sql` 创建。

---

## 6. 待写

- §6 配置与密钥（`.env`、profile 约定）
- §7 监控与告警
- §8 CI/CD（按路径触发，D00 §13.2）
- §9 备份（原 D03-Q4）

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.0 | 2026-12-11 | 存根；§2 从 D02 v0.4 §8.2 迁入 |
| v0.1 | 2026-12-11 | 新增 §3 代码骨架（ADR-009 Maven、ADR-010 JdbcClient + Flyway、包名 hk.citypulse）、§4 依赖选型（含 D02-Q4 定稿）、§5 本地运行环境 |
