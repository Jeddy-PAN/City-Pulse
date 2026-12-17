# P04-b 实施计划：全港气象站地图点位视角（ECharts Geo + 官方站点坐标）

| 项目 | 内容 |
|---|---|
| 文档编号 | P04-b |
| 日期 | 2026-12-17 |
| 依据 | D00 v0.13、D08 v0.2、P04（已完成，`fec33b7`）、`docs/reference/weather_stations.md` v0.2 |
| 范围 | 零后端改动，复用 `/api/v1/{metrics,latest}` 与前端静态站点坐标表 `web/src/data/hkWeatherStations.ts`；新增「全港地图」交互视角 |
| 状态 | 已完成（52/52 坐标全覆盖，构建、联调与静态 Review 均通过，待提交） |

---

## 0. 目标与验收标准（DoD）

| 项 | 目标 | 验收标准 |
|---|---|---|
| 1. 香港底图资产 | 静态内置香港 18 区轻量 GeoJSON（WGS84，不依赖外部瓦片服务） | `web/src/data/hk-districts.geo.json` 体积 < 150 kB，坐标与香港经纬度对齐 |
| 2. 站点坐标 100% 覆盖 | 核对实库 `GET /api/v1/entities?type=weather_station` 全部站点 | 52/52 站点全部命中 `lookupStationGeo(...)`（如个别 CSV 拼写差异补入 `aliases`） |
| 3. 全港地图交互视图 | 顶部新增第 3 个视角 Tab「全港地图 (`map`)」，支持 `visualMap` 着色、缩放平移、Hover 溯源、点击联动 | 6 个指标切换、缩放复位、点击点位打开右侧详情卡并支持一键跳转「单站脉搏」 |
| 4. 构建与响应式 | 延续 `echarts/core` 按需注册与分包 | `cd web && npm run build` 0 errors 且**无 >500 kB chunk 警告**；桌面/移动端均无横向溢出 |

---

## 1. 底图与 ECharts 按需扩展

1. **内置香港 18 区 GeoJSON**：
   - 下载轻量 WGS84 香港 18 区 GeoJSON 至 `web/src/data/hk-districts.geo.json`（推荐 Apache ECharts 官方示例资产 `https://echarts.apache.org/examples/data/asset/geo/HK.json`，约 30–60 kB；若需精简确保 < 150 kB 且坐标为标准 `[lon, lat]`）；
   - 在 `web/src/lib/echarts.ts` 中增量按需注册：`GeoComponent`、`ScatterChart`、`EffectScatterChart`、`VisualMapComponent`（及其 Option 类型），并在地图模块中通过 `echarts.registerMap('HK', ...)` 单次幂等注册；
   - 若 `echarts` chunk 因新增地图组件接近 500 kB，可在 `web/vite.config.ts` 的 `manualChunks` 中将 GeoJSON 拆为独立 `hk-geo` chunk（或懒加载 `import('../data/hk-districts.geo.json')`），确保全部产物 chunk 严格 `< 500 kB`。

2. **核对 52 站坐标 100% 匹配**：
   - Gemini App 已基于天文台官网（`https://www.hko.gov.hk/en/cis/stn.htm`）创建 `web/src/data/hkWeatherStations.ts`（64 站 + 别名索引）；
   - 实施前请针对本机 `GET /api/v1/entities?type=weather_station` 跑一次脚本校验，若有未命中的站名（例如大小写/括号差异），直接补入 `aliases` 或核对坐标，确保 0 漏点。

---

## 2. 「全港地图」视图设计（`web/src/components/StationMapView.tsx`）

### 2.1 入口与 URL 状态
- 顶部视图切换 Tab 扩展为 3 项：`全港对比 (overview)` / `全港地图 (map)` / `单站脉搏 (station)`；
- `urlState.ts` 的 `ViewMode` 扩展为 `'overview' | 'map' | 'station'`，`map` 模式同步 `view=map&metric=<metricId>&window=<range>`（与 `overview` 共用顶部的 6 指标切换条与最新快照 `/api/v1/latest`，零额外后端请求）；
- `map` 模式下点击「导出 CSV」导出当前指标的全港最新快照行（含 HKT 时间、站名、经纬度可选或沿用既有列头与 `source_file_id`）。

### 2.2 地图画布与视觉规范
- **底图配色**：延续项目暖纸色编辑风——海面背景 `#F5F6F7`，陆地区域 `#EEEDE8`、边界线 `#D2D0C8`，悬停区高亮 `#E6E4DC`，文字克制不杂乱；
- **点位着色（`visualMap` 连续色带）**：按当前指标语义配色，自动基于当前全港有效最小/最大值映射：
  - 气温：冷蓝 `#2B6CB0` → 暖米 `#E8B84B` → 砖红 `#C45A2D`
  - 相对湿度：浅沙 `#D9C5A0` → 青蓝 `#2B7A9E` → 深海 `#1B4965`
  - 平均风速 / 最大阵风：浅绿 `#74B49B` → 青绿 `#2D7A56` → 靛紫 `#6B4E71`
  - 海平面气压 / 能见度：浅灰蓝 `#9BB1C2` → 钢蓝 `#1F5F8B`
- **交互与标注**：
  - 支持 `roam: true`（滚轮缩放 + 拖拽平移），右上角提供「重置视角」按钮恢复默认中心与缩放；
  - 最高值与最低值两个极值站可用 `effectScatter` 或醒目外圈高亮；
  - Hover Tooltip（所有动态文本须经 `escapeHtml` 转义）：显示站点英文名、站码与海拔（如 `TMS · 955 m`）、当前观测值与单位、风向标签（如有）、HKT 观测时间及 `#sourceFileId` 前 8 位；
  - 地图容器始终挂载 + 兄弟覆盖层处理加载态与空态（遵循 P04 验证过的 React 19 安全模式），`ResizeObserver` + `dispose()` 清理完整。

### 2.3 点击点位联动（右侧详情卡）
- 桌面端采用 `lg:grid-cols-12`（左侧 8 列地图 + 右侧 4 列站点详情卡），移动端上下堆叠；
- 未点击点位时，右侧展示当前指标的**空间极值摘要**（最高/最低站、全港均值、已定位站点数 `matched / total` 及“点击地图上任意监测站查看详情”提示）；
- 点击地图上任意监测站后，右侧显示该站的：
  - 站名、官方站码、经纬度（4 位小数）、海拔（m）；
  - 当前指标最新观测值、风向（如有）、观测时间（HKT）及 `sourceFileId`；
  - 两个快捷跳转按钮：
    1. **查看单站全维脉搏**：直接切换至 `view='station'` 并选中该站；
    2. **加入全港折线对比**：将该站加入 `selectedEntities` 并切换至 `view='overview'`。

---

## 3. 联调与验收清单（Antigravity 执行）

1. 校验 `GET /api/v1/entities?type=weather_station` 与 `lookupStationGeo` 匹配率，在 `SYNC_STATE.md` 写明 `matched / total`；
2. `cd web && npm run build` 0 errors，且**无 >500 kB chunk 警告**；
3. 浏览器联调（连接本机最新后端）：
   - 控制台 `0` 报错；
   - 切至「全港地图」：验证气温（39 站）、平均风速（30 站 + 风向 Tooltip）、能见度（4 站）点位分布位置准确落在香港地图上；
   - 测试缩放/复位、点击站点弹出右侧详情、点击「查看单站全维脉搏」准确跳转并选中该站、刷新保留 `view=map&metric=...`；
   - 测试移动端 `390x844` 无横向溢出。
