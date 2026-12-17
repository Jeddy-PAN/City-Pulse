# P04 前端作品集打磨计划（工程瘦身 + 单站全维脉搏 + 交互完善）

| 项目 | 内容 |
|---|---|
| 文档编号 | P04 |
| 日期 | 2026-12-17 |
| 依据 | D00 v0.13、D08 v0.2、P03（已完成，`905b38e`） |
| 范围 | 零后端改动，完全复用 `/api/v1/{metrics,entities,latest,observations}`；聚焦 `web/` 打包瘦身、单站多指标联动视图与交互细节 |
| 状态 | 已完成（构建、联调与静态 Review 均通过，待提交） |

> 空间地图点位视角（需气象站经纬度，见 `docs/reference/weather_stations.md`）暂定为后续 P04-b：等本轮 4 项收口后，再从天文台/CSDI 官方空间数据源补齐站点坐标并接入地图视角。

---

## 0. 目标与验收标准（DoD）

| 项 | 目标 | 验收标准 |
|---|---|---|
| 1. 构建瘦身与工程规范 | `echarts/core` 按需引入 + `vite.config.ts` 用 `loadEnv` | `cd web && npm run build` 零报错且**无 >500 kB chunk 警告** |
| 2. 单站全维脉搏视图 | 顶部 Tab 切换「全港对比」/「单站脉搏」，同站 6 指标 3 组联动图 | 切换站点/时间窗正常拉取全部可用指标；3 组图表 `echarts.connect` 联动十字准星与 `dataZoom`；缺项指标优雅降级 |
| 3. 作品集级交互细节 | URL Query 状态同步 + CSV 导出 + 骨架屏/窄屏打磨 | 刷新页面保留当前视图/指标/窗口/站点；导出 CSV 含 HKT 时间与 `sourceFileId`；窄屏无横向溢出 |
| 4. 文档收口 | `D08-query-api.md`（移入 `/api/v1/latest`）与 `README.md` 同步 | 已由 Gemini App 完成，待本轮一并验证并提交 |

---

## 1. 工程规范与构建瘦身

1. **统一 ECharts 按需入口（推荐新建 `web/src/lib/echarts.ts`）**：
   - 从 `echarts/core` 导入 `echarts`；
   - 按需注册 `LineChart`、`GridComponent`、`TooltipComponent`、`LegendComponent`、`DataZoomComponent`、`AxisPointerComponent`（用于多图联动）、`CanvasRenderer`；
   - 所有图表组件统一从 `../lib/echarts` 引入，不再使用 `import * as echarts from 'echarts'`。
   - 若单 chunk 仍接近 500 kB，可在 `vite.config.ts` 的 `build.rollupOptions.output.manualChunks` 中将 `echarts` 拆为独立 vendor chunk。
2. **`web/vite.config.ts` 改用 `loadEnv`**：
   - 改为 `defineConfig(({ mode }) => { const env = loadEnv(mode, process.cwd(), ''); ... })`（配合 `@types/node` 或 Vite 内置类型，移除手写 `declare const process`），保留 `env.VITE_API_TARGET || 'http://localhost:8080'` 代理行为。

---

## 2. 新增「单站全维脉搏」视图（Single-Station Multi-Metric Pulse）

### 2.1 视图切换
- 顶部控制栏增加双模式切换 Tab：
  - **全港对比（`overview`）**：保留现有 5b 完整能力（指标切换 + 4 张 KPI 卡片 + 多站对比主图 + 全港实时排行榜）。
  - **单站脉搏（`station`）**：聚焦单个监测站的多维气象演变。

### 2.2 单站控制与数据加载
- 站点选择器：从 `/api/v1/entities?type=weather_station` 加载（按站点名排序，支持下拉或搜索选择），默认选中 `weather_station:HK Observatory`（若不存在则回退到 `weather_station:Chek Lap Kok` 或列表首项）。
- 时间窗口沿用 `24h` / `3d` / `7d`（基于当前已获取的全局或该站最新 `latestTs`，半开区间 `[from, to)` 同样对 `to` 加 1 秒包含最新点）。
- 并行调用 `/api/v1/observations` 拉取该站在当前窗口下 6 个指标的数据（`weather.temperature`、`weather.humidity`、`weather.wind.speed`、`weather.wind.gust`、`weather.pressure`、`weather.visibility`），使用单一 `AbortController` 管理请求取消。
- 顶部展示该站**最新快照条**（各可用指标的最新值 + 单位 + HKT 时间，某指标该站未观测时显示 `—` 而非报错或隐藏布局）。

### 2.3 三组联动图表（Small Multiples + `echarts.connect`）
统一绑定同一个 ECharts `group`（如 `station-pulse`），实现悬停十字准星与底部时间轴缩放同步：
1. **温湿组合**：左 Y 轴气温（`°C`）、右 Y 轴相对湿度（`%`）；
2. **风力组合**：同 Y 轴展示平均风速与最大阵风（`km/h`），Tooltip 展示 `attrs.wind_direction`（如有）；
3. **气压与能见度**：左 Y 轴海平面气压（`hPa`）、右 Y 轴能见度（`km`）。

若某组图表两个指标在该站均无数据，显示简洁空态卡片（如“该监测站未部署气压与能见度传感器”），不影响其余分组渲染。

---

## 3. 作品集级交互细节

1. **URL Query 状态同步（轻量 Hook，不引入 react-router）**：
   - 使用 `window.location.search` + `window.history.replaceState` 双向同步：
     - `view`：`overview` | `station`
     - `metric`：如 `weather.temperature`（`overview` 模式）
     - `window`：`24h` | `3d` | `7d`
     - `stations`：逗号分隔的实体短名或 ID（`overview` 模式）
     - `station`：单站实体 ID（`station` 模式）
   - 页面初始化时优先从 URL 读取合法值，非法值自动回退默认，不抛出异常。
2. **当前视图 CSV 导出（纯前端 Blob 下载）**：
   - 控制栏新增「导出 CSV」按钮：
     - `overview` 模式导出当前选中站点在当前指标与时间窗下的全部观测行；
     - `station` 模式导出当前单站在时间窗下的全部已加载指标行；
   - 列头：`ts_hkt,ts_utc,metric_id,entity_id,value,unit,wind_direction,source_file_id`；
   - 正确处理 CSV 字段转义（含逗号或双引号时加双引号包裹），文件名如 `city-pulse_<view>_<window>.csv`；无数据时按钮置灰禁用。
3. **加载骨架屏与响应式打磨**：
   - KPI 卡片与主图区域在首次加载或切换视图时提供轻量 Tailwind `animate-pulse` 骨架占位，减少布局跳动；
   - 确认 `1280x800` 桌面端与 `390x844` 移动端宽度下控制栏、图表与排行榜均无横向溢出。

---

## 4. 联调与验收清单（Antigravity 执行）

1. `cd web && npm run build`：0 TypeScript / Vite 错误，且主 chunk 与各 vendor chunk 均低于 500 kB（无 Vite chunk 警告）；
2. 重启或连接最新 5a 后端（含 `/api/v1/latest`），在浏览器验证：
   - 控制台 `0` 报错，所有 `/api/v1/*` 请求 `200 OK`；
   - 「全港对比」模式回归正常（指标切换、站点增删、排行过滤、URL 更新）；
   - 切至「单站脉搏」模式：`HK Observatory` 展示温湿/风力/气压能见度联动图；切换到仅测气温/风速的站点时缺失分组优雅显示空态；
   - 刷新浏览器后 URL 参数准确恢复当前视图与选项；
   - 点击「导出 CSV」可正常生成非空 CSV 文件（验证首行表头与 HKT 时间列）。
