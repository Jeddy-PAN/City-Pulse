# D07 衍生分析层（Python Analytics Worker）设计

| 项目 | 内容 |
|---|---|
| 文档编号 | D07 |
| 版本 | v0.2（已随 P07-c 扩展 `V8` 口岸分析表、领域前缀隔离与天气 × 客流跨领域任务） |
| 日期 | 2026-12-17 |
| 依据 | D00 v0.13（§5.5、§6.4、ADR-001）、D05 v0.1 |
| 状态 | V1 4 个分析器（`daily_summary`、`uhi`、`anomaly`、`border_flow`）均已落地验证 |

---

## 1. 职责与跨语言边界

衍生分析层由独立 Python 工程（`python/`，`analytics-worker`）实现，负责把 `core` 层的原始数值时间序列加工成可解释的聚合统计、空间特征、异常事件与跨领域对照，写入 `mart` schema 供服务层（D08）与前端展示。

- **DDL 归属（D00 §6.4）**：全部表结构由 Java 侧 Flyway 统一管理（`V7__mart.sql`、`V8__mart_border.sql`）；Python 侧**严禁执行 DDL**。
- **数据读写边界**：Python **只读 `core.*`**、**只写 `mart.*`**，不触碰 `raw`、`catalog`、`process`、`ops`。
- **多数据集领域隔离**：`db.py` 的 `max_observation_ts` 与 `fetch_observations` 支持按 `metric_prefix` 与 `grain` 过滤；天气 3 个 job 严格只读 `metric_prefix="weather."`，口岸任务只读 `metric_prefix="border.passengers.", grain="DAY"` 并在 SQL 侧直接聚合当日天气极值，避免多领域数据互相污染。
- **血缘与可复现（D00 §4.5）**：每次执行先写入 `mart.analysis_run`，所有结果行携带 `run_id` 与 `algo_version`（语义化版本，如 `v1.0.0`），便于追溯与算法升级对比。
- **幂等性（D00 P3）**：同一时间窗口 `[from, to)` 重复执行，结果表按业务主键/唯一键执行 `ON CONFLICT ... DO UPDATE`，不产生重复记录。
- **时区规范（D00 §4.3）**：所有 `timestamptz` 参数与存储均以 UTC 传输，按日聚合与展示日界严格按 `Asia/Hong_Kong`（HKT，UTC+8）切分。

---

## 2. 技术栈与工程结构

- **包管理与运行时**：`uv` + Python 3.13（`python/pyproject.toml`）。
- **核心依赖**：`psycopg[binary]`（psycopg 3）、`numpy`、`pydantic-settings`、`pytest`。
- **目录骨架**：
  ```
  python/
  ├── pyproject.toml
  ├── uv.lock
  ├── Dockerfile             # 常驻定时执行容器（供 compose --profile full）
  ├── src/citypulse_analytics/
  │   ├── __init__.py
  │   ├── config.py          # 从环境变量 / ../infra/.env 读取 PG 连接配置
  │   ├── db.py              # psycopg 3 连接、metric_prefix 隔离查询、SQL 日度天气聚合与 mart 写入
  │   ├── cli.py             # CLI 入口：run（--window / --border-days / --jobs）/ list-runs
  │   └── jobs/
  │       ├── __init__.py
  │       ├── daily_summary.py  # HKT 自然日气象站点统计
  │       ├── uhi.py            # 香港城市热岛指数（UHI）
  │       ├── anomaly.py        # 空间横截面 MAD + 单站短时突变双检测器
  │       └── border_flow.py    # 口岸日度汇总、节律、皇岗对比与天气 × 客流跨领域分析
  └── tests/
      ├── test_daily_summary.py
      ├── test_uhi.py
      ├── test_anomaly.py
      ├── test_border_flow.py
      └── test_cli_and_config.py
  ```

---

## 3. Mart 层表结构（`V7__mart.sql` + `V8__mart_border.sql`）

| 表名 | 迁移 | 业务主键 / 唯一键 | 用途 |
|---|---|---|---|
| `mart.analysis_run` | `V7` | `run_id` | 每次分析运行的审计记录（任务名、算法版本、时间窗、状态、统计摘要） |
| `mart.station_daily_summary` | `V7` | `(day_hkt, metric_id, entity_id)` | 按 HKT 自然日统计各气象站各指标的 `sample_count / mean / min / max / p50 / stddev` |
| `mart.urban_heat_island` | `V7` | `(ts, grain)` | 按时间桶计算香港市区与郊区低海拔参照站的平均温差 `uhi_delta` 及极值站 |
| `mart.anomaly_event` | `V7` | `unique (metric_id, entity_id, ts, detector)` | 异常观测事件（含基线值、鲁棒 Z 分数、分级与上下文 `details jsonb`） |
| `mart.border_daily_flow` | `V8` | `day_hkt` | 全港每日出入境汇总、7 日滚动均值、最繁忙口岸及跨领域当日天气特征与 `weather_flag` |
| `mart.border_summary_metric` | `V8` | `summary_key` | 专题洞察 JSONB 汇总（`weekday_vs_weekend_90d`、`huanggang_upgrade`、`weather_impact`） |

---

## 4. V1 核心分析算法

### 4.1 站点 HKT 日度汇总（`daily_summary`）
- 读取 `[window_from, window_to)` 内 `weather.*` 观测（按 `ts AT TIME ZONE 'Asia/Hong_Kong'` 归入 `day_hkt`）。
- 对每个 `(day_hkt, metric_id, entity_id)` 分组计算样本数、均值、最小值、最大值、中位数（P50）与样本标准差（单样本时 `stddev_val = NULL`）。

### 4.2 香港城市热岛指数（`uhi`）
- 指标：`weather.temperature`，粒度 `MIN_10`（同时支持按小时重采样扩展）。
- **分组原则（消除海拔递减率干扰）**：只选用低海拔监测站，显式排除大帽山（955m）、昂坪（593m）、大老山（572m）、山顶（406m）等高海拔山地站：
  - **市区核心组（urban）**：`HK Observatory`、`King's Park`、`Sham Shui Po`、`Kwun Tong`、`Kowloon City`、`Wong Tai Sin`、`Happy Valley`、`Hong Kong Park`；
  - **郊区低海拔参照组（rural）**：`Ta Kwu Ling`、`Lau Fau Shan`、`Shek Kong`、`Wetland Park`、`Tai Lung`、`Pak Tam Chung`、`Sai Kung`。
- 同一时刻 `ts` 至少同时有 ≥ 3 个市区站与 ≥ 3 个郊区站有效观测时，计算：
  $$\text{uhi\_delta} = \bar{T}_{\text{urban}} - \bar{T}_{\text{rural}}$$
  并同步记录该时刻全港（含山地站）最高/最低气温站点。

### 4.3 双检测器异常识别（`anomaly`）
为在本地仅累积数天历史数据时即可产出可解释异常，V1 采用不依赖长周期历史基线的两类鲁棒检测器（仅作用于 `weather.*`）：

1. **空间横截面 MAD（`detector = 'spatial_mad'`）**：
   - 针对同一 `(metric_id, ts)` 下全港所有监测站（有效站点数 ≥ 5），计算中位数 $M$ 与绝对中位差 $\text{MAD} = \text{median}(|x_i - M|)$；
   - 修正 Z 分数：$z_i = 0.6745 \cdot (x_i - M) / \text{MAD}$（当 $\text{MAD} < 10^{-6}$ 时跳过，避免所有站点读数一致导致除零）；
   - 分级阈值：$|z| \ge 3.5$ 记为 `warning`，$|z| \ge 5.0$ 记为 `critical`；`details` 记录 `median`、`mad` 与参与站点数。
   - 对 `weather.temperature` 在 `details` 中标注山地站或海陆属性，方便前端解释与过滤（如大帽山高海拔低温）。
2. **单站短时突变（`detector = 'temporal_jump'`）**：
   - 针对同一 `(metric_id, entity_id)`，对比当前观测与前 60 分钟窗口中位数（至少 3 个历史点）的差值 $\Delta = x_t - M_{\text{prev\_60m}}$；
   - 按指标物理阈值触发（如气温 $|\Delta| \ge 3.0\,^\circ\text{C}$ 为 `warning`、$\ge 5.0\,^\circ\text{C}$ 为 `critical`；风速 $|\Delta| \ge 15\,\text{km/h}$ 为 `warning`、$\ge 25\,\text{km/h}$ 为 `critical`；相对湿度 $|\Delta| \ge 20\%$ 为 `warning`）。

### 4.4 口岸客流与天气跨领域分析（`border_flow`）
- 独立按 `--border-days`（默认 `365` 天）拉取 `border.passengers.%`（`DAY` 粒度），同时用单条 SQL 在数据库侧按 `(ts AT TIME ZONE 'Asia/Hong_Kong')::date` 聚合 `weather.temperature`（日均/最高）、`weather.wind.gust`（最大阵风）、`weather.visibility`（最低能见度）。
- **天气分级标签（`weather_flag`）**：无重叠天气观测标 `unknown`；命中高温（`max_temp >= 33.0°C`）、强阵风（`max_gust >= 63.0 km/h`）、低能见度（`min_visibility <= 3.0 km`）中 ≥2 项标 `adverse`，命中 1 项标对应标签，0 项标 `normal`。
- **3 条专题洞察（写入 `mart.border_summary_metric`）**：
  - `weekday_vs_weekend_90d`：近 90 天工作日 vs 周末日均总客流、出入境及周末溢价 `%`；
  - `huanggang_upgrade`：以 `2026-10-12` 为界，对比合并后 `control_point:Huanggang` 升级前 60 天 vs 升级后日均客流及港人/内地访客结构变化；
  - `weather_impact`：按已重叠天数分组对比 `normal` vs 非正常天气日全港与机场（`control_point:Airport`）日均客流，无恶劣天气重叠日时优雅返回 `adverse_days = 0`、`delta_pct = null`。

---

## 5. 运行与调度演进

- **V1（当前）**：支持手工 CLI 与全栈 Docker Compose 常驻容器每 30 分钟自动执行：
  - `uv run citypulse-analytics run --window 7d`（默认执行全部 4 个 job，天气按 `7d`、口岸按 `--border-days 365`）；
  - `uv run citypulse-analytics run --jobs border_flow --border-days 365`；
  - `uv run citypulse-analytics list-runs --limit 10`。
- **V2（对接 D06）**：增加 `outbox_event` 消费者轮询 `ObservationsUpserted`，合并受影响时间窗口后按需触发对应领域的分析任务。
