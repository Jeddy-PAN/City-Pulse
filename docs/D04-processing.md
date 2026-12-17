# D04 处理层设计

| 项目 | 内容 |
|---|---|
| 文档编号 | D04 |
| 版本 | v0.2（已随 P07-a 扩展纯日期、实体别名归一化、维度拆指标与大批量分片写入） |
| 日期 | 2026-12-17 |
| 状态 | V1 CSV 切片已支撑多数据集落地（`hko.regional_weather` + `immd.daily_passenger`）；多格式解码与 schema 版本切换待后续扩展 |

> 遵循 D00 §0.1：本文只记录处理层的通用框架、映射模型与运行规则；具体数据集的列映射见各数据集档案与 `datasets/<dataset_id>/mappings/*.yaml`。

---

## 1. 职责与模块边界

处理层（`hk.citypulse.process`）负责将原始层（`rawstore`）落地的原始字节流解码、标准化并幂等写入统一模型（`core`）。

- **允许依赖**：`shared`、`catalog :: api`、`rawstore :: api`、`core :: api`（由 `ModularityTests` 强制约束）。
- **私有存储**：仅读写 `process` schema（`V6__process.sql`），不直接访问 `raw.*` 或 `core.*` 表。

## 2. 处理流水线

```
RawFileLanded / RawBundleLanded / 手工触发
  → 过滤：仅处理主变体（variant == resource.primaryVariant()），跳过 labels_only 等非主变体
  → RawStore.open() / forEachNewMember() 读取原始字节
  → 格式解码器（V1：轻量 RFC 4180 CSV 解析器）
  → 按 MappingSpec 映射：时间解析（HKT，支持 datetime/date）→ 实体构造与别名归一化 → 维度拆指标路由（可选 split_by）→ 数值清洗与缺测过滤 → 附加 attrs
  → CoreWriter 幂等写入（dim_metric、dim_entity、observation；5,000 行分片批量 upsert）
  → 记录 process.file_status
```

### 2.1 解码器约定（V1 CSV）
- V1 使用手写轻量 RFC 4180 解析器（`CsvParser`），零额外第三方依赖。
- 必须处理：UTF-8 BOM（`\uFEFF`）剥离、双引号包裹与 `""` 转义、引号内逗号/换行、CRLF/LF、行尾多余逗号容忍、空行与纯逗号空行跳过。
- 后续接入 XLSX / JSON / XML 数据源时，按 `format` 字段扩展解码器实现，保持下游映射接口不变。

### 2.2 映射配置模型（`MappingSpec`）
映射配置文件存放在 `datasets/<dataset_id>/mappings/*.yaml`，由资源配置中的 `mapping` 字段引用，在 `contracts/catalog/dataset.schema.json` 中以正则 `^mappings/[a-z0-9_.-]+\.yaml$` 约束路径安全，应用启动时即加载并校验合法性（fail-fast）。

核心字段：
- `format`：文件格式（V1 为 `csv`）。
- `time`：`column`（时间列）、`type`（可选，`datetime` 默认或 `date`；`date` 按 `LocalDate.atStartOfDay(zone)` 转为 HKT 当日 00:00 对应 UTC `Instant`）、`pattern`（`DateTimeFormatter` 格式）、`timezone`（默认 `Asia/Hong_Kong`）、`grain`（`Grain` 枚举）。
- `entity`：`type`（实体类型前缀）、`column`（实体名称列）、可选 `aliases`（原始实体名 → 规范名映射表，解决历史更名导致的序列断裂），生成 `entity_id = "<type>:<canonical_name>"`。
- `split_by`（可选）：按维度列值将同一指标模板拆分为多个独立 `metric_id`，含 `column`（维度列）与 `values`（列值 → `{split}` 替换后缀映射）；启用时强制校验每条 `metric_id` 包含 `{split}` 占位符，并拒绝未配置的未知维度值。
- `missing_values`：缺测标记集合（默认 `["N/A", "-", ""]`，大小写不敏感）。
- `metrics`：支持**单行拆出多指标**，每项包含 `metric_id`、`column`、`unit`、`description`、可选 `strip_suffix`（剥离单位后缀）及可选 `attrs`（将非数值维度列挂入观测点的 `attrs` jsonb）。

> 示例：
> - 天气（`hko.regional_weather`）：风速 CSV 单行同时产出 `weather.wind.speed` 与 `weather.wind.gust`，并将方位文字挂到 `attrs.wind_direction`；能见度通过 `strip_suffix: " km"` 去除单位后转数值。
> - 口岸客流（`immd.daily_passenger`）：通过 `time.type: date` 解析 `dd-MM-yyyy`，通过 `entity.aliases` 将历史 `Lok Ma Chau` / `Macau Ferry Terminal` 归并至 `Huanggang` / `Macao Ferry Terminal`，并通过 `split_by` 按 `Arrival / Departure` 将 4 个数值列展开为 8 条独立指标。

### 2.3 数据质量与缺测规则
- **缺测严禁填 0**：命中 `missing_values` 的数值跳过该指标点；命中 `missing_values` 的属性列不写入 `attrs`。
- **千分位逗号容错与有限数值校验**：解析数字前自动剥离千分位逗号 `,`（如 `"12,345"`）；解析后的 `double` 必须满足 `Double.isFinite`，否则按解析失败隔离，避免将 `NaN`/`Infinity` 写入 PostgreSQL。
- **缺列 / 非法时间 / 非法数字**：立即中断当前文件处理，标记 `failed` 并记录错误摘要，不污染 `core.observation`。

## 3. 处理状态表（`process.file_status`）

| 字段 | 说明 |
|---|---|
| `file_id`（PK） | 逻辑关联 `raw.file.file_id`（不建跨 schema 物理外键） |
| `resource_id` / `variant` | 归属资源与变体 |
| `status` | `succeeded` / `failed` / `skipped` |
| `rows_read` / `rows_written` | 读取数据行数与写入观测点数 |
| `error` | 截断后的失败或跳过原因（上限 1,000 字符） |
| `duration_ms` / `processed_at` | 处理耗时与完成时间（UTC `timestamptz`） |

## 4. 事件驱动、事务边界与重跑

- **事件监听**：通过 `@ApplicationModuleListener` 监听 `RawFileLanded`（单文件）与 `RawBundleLanded`（调用 `RawStore.forEachNewMember` 顺序处理包内新版本）。
- **单文件独立事务**：每个文件的 `CoreWriter` 写入与 `process.file_status` 更新包裹在 `PROPAGATION_REQUIRES_NEW` 独立事务中。既避免嵌套在 `RawStore.forEachNewMember` 的 `@Transactional(readOnly = true)` 中被阻断，又保证存档包内单文件异常仅记录自身 `failed`，不回滚同包其他文件。
- **幂等与手工补跑**：重复处理同一 `file_id` 时，`core.observation` 与 `process.file_status` 均按主键 upsert；`local` profile 开放 `/admin/process/resource/{resourceId}`（支持 `from`/`to`/`force`）与 `/admin/process/file/{fileId}` 供本地补跑历史文件。

## 5. 已知局限与后续演进（V2 预留）

1. **连接池占用优化**：当前处理存档包时外层只读事务与内层 `REQUIRES_NEW` 会同时占用 2 个连接；未来多源站高并发补数时，改为先读取成员列表并关闭只读事务，再顺序解包处理。
2. **异常分级重试**：当前统一捕获 `RuntimeException` 记 `failed`；后续区分数据解析异常（不重试）与瞬时数据库异常（向外抛交由 Modulith 事件注册表重试）。
3. **多版本 Schema 与明细型数据**：后续接入列结构随历史演进的资源时，在 `CatalogConfigReader` 与 `MappingRegistry` 启用 `schema_versions`；明细型记录（如航班）落入 `staging` 宽表后再聚合指标进 `core`。
