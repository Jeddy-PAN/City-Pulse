# P07 第 8 步实施计划：接入第 2 个数据集（`immd.daily_passenger` 口岸每日出入境人次）

| 项目 | 内容 |
|---|---|
| 文档编号 | P07 |
| 日期 | 2026-12-17 |
| 依据 | D00 v0.13、D04 v0.1、D05 v0.1、D08 v0.3、`docs/datasets/immd.daily_passenger.md` v1.0 |
| 范围 | P07-a：后端全链路打通；P07-b：前端双领域隔离 +「口岸客流」看板；P07-c：Python `border_flow` 与跨领域（天气 × 客流）分析 |
| 状态 | P07-a 已提交（`fb982d5`）；P07-b Review 通过待提交；P07-c 待启动 |

---

## 0. 阶段拆分

| 子步骤 | 负责端 | 目标 | 状态 |
|---|---|---|---|
| **P07-a（后端打通）** | Gemini App（档案 v1.0 + YAML 配置）→ Antigravity（`process` 通用升级 + 单测/集成测试 + 实库全量抓取与 API 验收）→ Gemini App Review | 跑通 `immd.daily_passenger` 全量 2021～2026 数据至 `core.*` 与 `/api/v1/*`（64,350 行 → 257,392 观测点，110 tests 全绿） | ✅ 已提交（`fb982d5`） |
| **P07-b（前端看板）** | Gemini App（Spec 定稿）→ Antigravity（前端双领域隔离 + `BorderFlowView` 实现与浏览器联调）→ Gemini App Review | 顶部领域切换（「气象监测」/「口岸客流」按 `datasetId` 隔离指标）+ 口岸出入境 KPI、趋势图、16 口岸排行、单口岸客群构成与 CSV 导出 | ✅ Review 通过，待提交 |
| **P07-c（Python 分析）** | Gemini App（DDL + Spec）→ Antigravity（Flyway `V8` + Python `border_flow` + 跨领域分析 API & 洞察卡片）→ Gemini App Review | 工作日/周末节律、皇岗口岸升级前后对比、恶劣天气 × 口岸客流跨领域关联分析 | 待启动 |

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

---

## 3. P07-b 实施细则（前端双领域隔离 +「口岸客流」看板，不改后端与 Python）

### 3.1 顶层领域切换与 `datasetId` 指标隔离
- **领域状态与 URL 同步（`web/src/lib/urlState.ts` + `web/src/App.tsx`）**：
  - 新增 `DomainMode = 'weather' | 'border'`（默认 `'weather'`，向后兼容无 `domain` 参数的既有 URL）；
  - 顶部导航栏增加清晰的一级领域切换器：**「气象监测」** / **「口岸客流」**；
  - **按 `datasetId` 严格隔离指标**：
    - 气象领域仅消费 `metrics.filter(m => m.datasetId === 'hko.regional_weather')`（恢复清爽的 6 个气象指标 Tab，杜绝 `border.*` 指标混入）；
    - 口岸领域消费 `metrics.filter(m => m.datasetId === 'immd.daily_passenger')`（8 条 `border.passengers.{arrival,departure}.*`）与 `fetchEntities('control_point')`；
  - 顶部副标题与底部合规 Data Source 页脚随当前领域动态切换（口岸领域标注 `Data Source: DATA.GOV.HK & Immigration Department (ImmD) · Statistics on Daily Passenger Traffic (Daily)`）；
  - 口岸领域 URL 同步：`?domain=border&brange=<30d|90d|1y|all>[&cp=<entityId>]`。

### 3.2 口岸主数据静态映射（`web/src/data/hkControlPoints.ts`）
- 新建轻量静态表，为 16 个归一化口岸提供中文名称与通道类别（`陆路` / `高铁` / `航空` / `海路` / `港珠澳大桥`），未命中时优雅回退英文原名。

### 3.3 「口岸客流」看板（`web/src/components/BorderFlowView.tsx`）
延续暖纸色编辑风，**仅复用已注册的 `echarts/core` `LineChart`（不引入 `BarChart`/`PieChart` 等新 ECharts 模块，确保 `echarts` chunk 维持 ~458 kB、0 `>500 kB` 警告）**：

1. **顶部时间窗口控制（口岸专用）**：
   - 提供 `30d` / `90d`（默认） / `1y` / `all`（`2021-01-01` 至今）；
   - **防 `limit=10000` 静默截断规则**：全港 16 口岸合并查询在 `30d`（~480 条）、`90d`（~1,440 条）、`1y`（~5,840 条）下均低于单次 `10,000` 上限；当选择 `all` 且处于「全港总览」模式时，按年份分片并行拉取再合并，确保 2021～2026 完整无截断；在「单口岸深挖」模式下单口岸 6 年仅 ~2,175 条，单次请求即完整覆盖。
2. **4 张口岸 KPI 卡片**（基于最新一日 `GET /api/v1/latest` 汇总）：
   - 最新一日全港总入境人次（标注 HKT 日期，如 `2026-12-16 HKT`）
   - 最新一日全港总出境人次
   - 当日净流入 / 净流出（`arrival - departure`，带正负号与语义色）
   - 最繁忙口岸（按当日入+出合计排序，显示中英文名、当日总人次与全港占比 %）
3. **每日出入境趋势与客群构成图（ECharts `LineChart`）**：
   - **全港总览模式（默认）**：展示全港每日总入境、总出境与净流量（可图例开关），带底部 `dataZoom` 与 `escapeHtml` 转义 Tooltip（日期 HKT、千分位数字）；
   - **单口岸深挖模式**（点击下方排行任意口岸进入，顶部提供「返回全港总览」按钮与口岸下拉选择器）：展示该口岸每日入境/出境总人次，并提供**客群构成切换**（总人次对比 vs 香港居民 / 内地访客 / 其他访客 3 线对比，支持切换看入境或出境）；
   - 容器常驻 + 兄弟覆盖层处理加载/错误/空态，`ResizeObserver` + `dispose()` 清理完整，全部请求接入 `AbortController`。
4. **各口岸最新一日排行与客群占比表**（纯 HTML/Tailwind 横向比例条）：
   - 列出全部 16 个口岸最新一日入境、出境、合计人次与全港占比进度条，按合计降序排列，标注通道类型徽章；
   - 点击任意口岸行即可切入「单口岸深挖」模式，高亮当前选中口岸。
5. **CSV 导出（复用顶部「导出 CSV」按钮）**：
   - 口岸领域下点击「导出 CSV」导出当前时间窗口与视角（全港汇总或选中口岸）的日度客流序列（UTF-8 BOM，字段含 `day_hkt,scope,arrival_total,departure_total,net_flow`；单口岸模式附带 `hk_residents,mainland_visitors,other_visitors`），文件名 `city-pulse_border_<brange>.csv`。

### 3.4 P07-b 验收标准（Definition of Done）
1. `cd web && npm run build` 0 errors 且 **0 `>500 kB` chunk 警告**；
2. 连接含全量天气 + `immd` 实库数据的本地后端做端到端浏览器联调（桌面 `1280x800` + 移动端 `390x844`）：
   - 控制台 `0` 报错，无非中止请求失败；
   - **气象监测领域**：指标栏严格只显示 6 个气象指标（无 `border.*` 混入），4 视图回归正常；
   - **口岸客流领域**：4 张 KPI 卡片、每日出入境趋势图（`30d`/`90d`/`1y`/`all` 均完整无截断）、16 口岸排行与占比条均正常渲染；点击任意口岸（如 `Lo Wu`、`Airport`、`Huanggang`）进入单口岸深挖并切换客群构成正常；直接刷新 `?domain=border&brange=90d&cp=...` 恢复状态；导出 `city-pulse_border_*.csv` 成功；移动端 `390x844` 零横向溢出。
