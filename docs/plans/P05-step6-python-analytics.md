# P05 第 6 步实施计划：Python 衍生分析层（D07）与前端洞察视图

| 项目 | 内容 |
|---|---|
| 文档编号 | P05 |
| 日期 | 2026-12-17 |
| 依据 | D00 v0.13、D05 v0.1、D07 v0.1、D08 v0.2 |
| 范围 | P05-a：Flyway `V7__mart.sql` + `python/` 分析 worker（3 个核心算法 + 单测 + 实库冒烟）；P05-b：Java 只读 API + 前端「城市洞察」视角 |
| 状态 | P05-a 已完成（迁移、单测、实库幂等冒烟与静态 Review 均通过，待提交）；P05-b 待启动 |

---

## 0. 阶段拆分

| 子步骤 | 负责端 | 目标 | 状态 |
|---|---|---|---|
| **P05-a** | Gemini App（DDL + 文档）→ Antigravity（`python/` 实现、测试与实库冒烟）→ Gemini App Review | `V7__mart.sql` + `python/`（`uv` + `psycopg 3` + 3 个分析器 + `pytest`） | ✅ 已完成（100 Java + 10 Python 全绿，Review 通过） |
| **P05-b** | Gemini App（接口契约与规划）→ Antigravity（Java `query` + `web/` 实现与联调）→ Gemini App Review | `/api/v1/analytics/{uhi,anomalies,daily-summary}` + `web/`「城市洞察」Tab | 待 P05-a 提交后启动 |

---

## 1. P05-a 实施细则（本轮范围）

### 1.1 Java 侧迁移验证（`V7__mart.sql`）
- Gemini App 已创建 `java/src/main/resources/db/migration/V7__mart.sql`（含 `mart.analysis_run`、`mart.station_daily_summary`、`mart.urban_heat_island`、`mart.anomaly_event`）；
- Antigravity 首先执行 `cd java && ./mvnw verify`，确认 `V7__mart.sql` 在 Testcontainers PG17 上迁移无误且全部 100 个 Java 测试保持全绿；
- 如本地长期运行的 PG 尚未执行 `V7__mart.sql`，重启一次本地 Spring Boot（或通过 Flyway 应用迁移）使本地库同步建出 `mart.*` 四张表。

### 1.2 `python/` 工程初始化（`uv`）
- 在仓库根目录创建 `python/`：
  - `pyproject.toml`：包名 `citypulse-analytics`，Python `>=3.12`，依赖 `psycopg[binary]>=3.2`、`numpy>=2.0`、`pydantic-settings>=2.6`，开发依赖 `pytest>=8.0`，配置 CLI entry point `citypulse-analytics = "citypulse_analytics.cli:main"`；
  - 使用 `uv sync` 生成 `python/uv.lock`（入库），确保 `.venv/` 被 `.gitignore` 忽略。
- 数据库连接配置（`config.py`）：
  - 支持 `DATABASE_URL` 或分项环境变量（`POSTGRES_HOST` 默认 `localhost`、`POSTGRES_PORT` 默认 `5432`、`POSTGRES_DB`、`POSTGRES_USER`、`POSTGRES_PASSWORD`），默认自动回退读取 `../infra/.env`（不把密钥写进代码或日志）。

### 1.3 3 个核心分析器实现（对齐 D07 §4）
1. **纯计算与 IO 分离**：每个分析器把核心数值计算写成纯函数（输入列表/数组，输出结构化 dataclass），便于脱离数据库做快速、完备的 `pytest` 单元测试。
2. **血缘与幂等写入**：
   - `run` 命令开头在 `mart.analysis_run` 插入 `status = 'running'` 记录（生成 UUIDv4 `run_id`）；
   - 依次执行 `daily_summary`、`uhi`、`anomaly`（支持 `--jobs` 子集过滤），均使用 `ON CONFLICT ... DO UPDATE` 幂等写入；
   - 全部成功则更新 `status = 'succeeded'`、`finished_at = now()`、`summary` 写入各表写入条数；异常时更新 `status = 'failed'` 与 `error_message` 并返回非零退出码。
3. **时间窗口解析**：
   - `--window 7d`（支持 `24h` / `3d` / `7d` / `30d`）时，先查 `SELECT max(ts) FROM core.observation` 作为锚点（`to = max_ts + 1s`，`from = max_ts - window`），避免本地停抓时窗口空跑；
   - 也支持显式 `--from` / `--to`（ISO-8601 UTC 或带偏移量时间）。

### 1.4 验收标准（P05-a DoD）
1. **Java 回归**：`cd java && ./mvnw verify` 全部通过（0 failed / 0 skipped），确认 `V7__mart.sql` 迁移干净；
2. **Python 单测**：`cd python && uv run pytest` 全绿，覆盖：
   - `daily_summary`：HKT 跨 UTC 午夜分日正确性、单样本 `stddev=None`、空输入；
   - `uhi`：市区/郊区均温与 `uhi_delta` 计算、高海拔山地站不参与分组但参与全港极值、样本数不足（<3 站）时跳过；
   - `anomaly`：空间横截面 MAD（含 `MAD=0` 除零保护与 `warning`/`critical` 分级）、短时突变检测边界；
3. **实库冒烟与幂等验证**：
   - 对本地已有天气数据的 PG 连续执行两次 `cd python && uv run citypulse-analytics run --window 7d`；
   - 核实 `mart.analysis_run` 有 2 条 `succeeded` 记录，`mart.station_daily_summary`、`mart.urban_heat_island`、`mart.anomaly_event` 均有真实产出且第二次重跑后总行数不变（幂等）；
   - 运行 `cd python && uv run citypulse-analytics list-runs` 输出整洁摘要。
