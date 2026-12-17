# P07 第 8 步实施计划：接入第 2 个数据集（`immd.daily_passenger` 口岸每日出入境人次）

| 项目 | 内容 |
|---|---|
| 文档编号 | P07 |
| 日期 | 2026-12-17 |
| 依据 | D00 v0.13、D04 v0.1、D05 v0.1、D08 v0.3、`docs/datasets/immd.daily_passenger.md` v1.0 |
| 范围 | P07-a：配置落盘 + `process` 通用映射能力升级 + 实库跑通 `/api/v1/*`；P07-b：Python 口岸/跨领域分析 + 前端「口岸客流」领域视角 |
| 状态 | P07-a 实库验收与静态 Review 通过，待提交；P07-b 规划就绪 |

---

## 0. 阶段拆分

| 子步骤 | 负责端 | 目标 | 状态 |
|---|---|---|---|
| **P07-a（后端打通）** | Gemini App（档案 v1.0 + YAML 配置）→ Antigravity（`process` 通用升级 + 单测/集成测试 + 实库全量抓取与 API 验收）→ Gemini App Review | 跑通 `immd.daily_passenger` 全量 2021～2026 数据至 `core.*` 与 `/api/v1/*`（64,350 行 → 257,392 观测点，110 tests 全绿） | ✅ Review 通过，待提交 |
| **P07-b（分析 + 前端）** | Gemini App（Spec 设计）→ Antigravity（前端领域隔离 +「口岸客流」视角 + Python `border_flow`）→ Gemini App Review | 顶部领域切换（「气象监测」/「口岸客流」隔离指标）、口岸客流趋势/排行/客群构成与跨领域（天气 × 客流）分析 | 待确认启动 |

---

## 1. P07-a 实施细则

### 1.1 已落盘静态配置（Gemini App 完成）
- `datasets/immd.daily_passenger/dataset.yaml`（严格通过 `contracts/catalog/dataset.schema.json` 校验）
- `datasets/immd.daily_passenger/mappings/main.yaml`

### 1.2 `process` 模块通用能力升级（Antigravity 实施）
严格保持**领域无关、向后兼容现有 5 份天气 `mappings/*.yaml`**（以下新增字段全部可选）：

1. **`MappingSpec.java` & `MappingLoader.java`**：
   - `TimeSpec` 新增可选枚举 `TimeType`（`DATETIME` 默认 / `DATE`），对应 YAML `time.type: date | datetime`（大小写不敏感，缺省 `DATETIME`）。
   - `EntitySpec` 新增可选 `Map<String, String> aliases`（默认 `Map.of()`），对应 YAML `entity.aliases`（原始值精确匹配 → 规范名）。
   - `MappingSpec` 新增可选 `SplitSpec splitBy`（`String column`, `Map<String, String> values`，默认 `null`），对应 YAML `split_by`：
     - `split_by.column` 必填，指定拆分的维度列（如 `"Arrival / Departure"`）；
     - `split_by.values` 必填非空，指定列值到指标占位符的映射（如 `Arrival -> arrival`、`Departure -> departure`）；
     - 当 `splitBy != null` 时，校验每条 `MetricSpec.metricId` 包含 `{split}` 占位符，并拒绝未配置映射的未知拆分值（或清晰报错）。

2. **`CsvMapper.java`**：
   - **纯日期解析**：`TimeType.DATE` 时用 `LocalDate.parse(rawTime, timeFmt).atStartOfDay(spec.time().zone()).toInstant()`；`DATETIME` 保持原逻辑不变。
   - **实体别名归一化**：读取原始实体名 `trim()` 后，先查 `spec.entity().aliases().getOrDefault(rawName, rawName)` 再构造 `EntityInfo.simple(spec.entity().type(), canonicalName)`。
   - **维度拆指标路由**：
     - 若 `spec.splitBy() != null`：
       - 展开 `metrics` 注册列表：对每个 `MetricSpec` × `splitBy.values().values()` 生成去重排序后的 `MetricInfo`（`metricId.replace("{split}", suffix)`，如 `border.passengers.arrival.total`）；
       - 逐行读取 `splitColIdx` 列值，查找对应 `suffix`（若未命中 `splitBy.values()` 则抛出清晰 `IllegalArgumentException`），将该行生成的 `ObservationPoint` 路由到替换后的 `metricId`。
   - **数值千分位逗号容错**：`parseValue` 在 `Double.parseDouble` 前将数字中的 `,` 去除（如 `"12,345"` → `"12345"`），兼容常见统计报表格式；仍严格校验 `Double.isFinite`。
   - **空行与行尾空列容错**：确保 `CsvParser` 跳过纯空行，行尾多出的空列不影响按表头索引取值。

3. **`CoreRepository.java`（大批量分片 upsert 优化）**：
   - `immd.daily_passenger` 单份 CSV 约 64,000+ 行（~256,000 条 `ObservationPoint`）；将 `upsertObservations` 内部按固定批次（如每批 `5,000` 条）循环执行 `batchUpdate`，避免单次大批量参数数组占用过多堆内存。
   - 保持现有主键排序去重与幂等 `ON CONFLICT DO UPDATE` 语义不变。

4. **测试覆盖**：
   - **单测**（`MappingLoaderTests` / `CsvMapperTests`）：
     - 加载 `datasets/immd.daily_passenger/mappings/main.yaml` 并校验展开为 8 个 `MetricInfo`；
     - 用真实结构样片测试 `dd-MM-yyyy` → HKT 00:00 UTC、`Arrival`/`Departure` 拆分、`Macau Ferry Terminal` → `Macao Ferry Terminal` 与 `Lok Ma Chau` → `Huanggang` 归一化、千分位逗号、行尾多余空逗号、缺测跳过；
     - 验证现有 5 份天气映射 100% 向后兼容；
   - **Catalog 校验测试**：确保新增 `datasets/immd.daily_passenger/dataset.yaml` 通过既有 `CatalogLoader` / JSON Schema 校验与 `ModularityTests`；
   - **Testcontainers 集成测试**：验证 `immd` 样例入库后 `GET /api/v1/metrics`、`GET /api/v1/entities?type=control_point`、`GET /api/v1/latest?metric=border.passengers.arrival.total&grain=DAY`、`GET /api/v1/observations?...&grain=DAY` 全绿。

### 1.3 实库端到端冒烟（Antigravity 验收）
1. 本地启动 `db` 与后端（`local` profile），确认启动期自动加载 `immd.daily_passenger` 并通过 JSON Schema 校验；
2. 触发一次实时抓取（`POST /admin/ingest/run-now?resourceId=immd.daily_passenger.main`），等待自动事件消费完成处理（或在 `process.file_status` 确认 `SUCCEEDED`）；
3. 核对数据库与 HTTP API：
   - `core.metric` 新增 8 条 `border.passengers.*` 指标（总计 14 条）；
   - `core.entity` 中 `entity_type = 'control_point'` 列表干净无重复（`Macau Ferry Terminal` 与 `Lok Ma Chau` 已合并进 `Macao Ferry Terminal` / `Huanggang`，`Lok Ma Chau Spur Line` 独立保留）；
   - `GET /api/v1/latest?metric=border.passengers.arrival.total&grain=DAY` 返回最新一日各口岸入境人次；
   - `GET /api/v1/observations?metric=border.passengers.arrival.total&entity=control_point:Airport&grain=DAY&from=2026-12-01T00:00:00Z&to=2026-12-18T00:00:00Z` 返回完整日度序列；
   - 核对全量处理耗时与 `core.observation` 行数（记录到 `SYNC_STATE.md`）。

---

## 2. P07-a 验收标准（Definition of Done）
1. `cd java && ./mvnw verify` 全绿（0 failed / 0 skipped，含 `ModularityTests` 与新增 `immd` 单测/集成测试）；
2. 真实抓取 `immd.daily_passenger.main` 全量历史（2021-01-01 至今）落地成功、零报错，`/api/v1/{metrics,entities,latest,observations}` 均返回 200 且数据准确；
3. 既有天气数据、Python 分析与前端 4 视图回归不受影响（`cd python && uv run pytest`、`cd web && npm run build` 保持全绿）。
