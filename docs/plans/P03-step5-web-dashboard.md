# P03 第 5 步实施计划：前端作品集看板（5a 最新快照接口 + 5b web/ 看板）

| 项目 | 内容 |
|---|---|
| 文档编号 | P03 |
| 日期 | 2026-12-17 |
| 依据 | D00 v0.13、D05 v0.1、D08 v0.1、P02（已完成） |
| 范围 | 5a 后端 `GET /api/v1/latest` 接口；5b `web/` 前端可视化看板（React + TypeScript + Vite + Tailwind + ECharts） |
| 状态 | 已完成（5a/5b 验证与静态 Review 均通过，待提交） |

> 路线定位：正式工程作品集前端，先把已落地的香港各区天气（6 指标、52 站、10 分钟时序）做出高质感交互看板；Python 分析层（D07）与更多数据集在看板跑通后再叠加。

---

## 0. 总览

| 子步骤 | 负责端 | 目标 | 状态 |
|---|---|---|---|
| 5a | Gemini App 编码 → Antigravity 验证 | `CoreQuery.latestObservations` + `GET /api/v1/latest` + 单测/集成测试 | ✅ 已完成（100/100 通过） |
| 5b | Antigravity 编码与联调 → Gemini App Review | `web/`（React + TS + Vite + Tailwind + ECharts）第一屏城市天气脉搏看板 + 本地联调 | ✅ 已完成（构建、联调与 Review 通过） |

---

## 1. 5a 后端：`GET /api/v1/latest`

### 1.1 目标
一次请求返回某指标下全港所有监测站的最新一条观测值与全局最新时间戳，供前端渲染 KPI 极值卡片与站点实时排行榜，避免拉取全量历史再前端聚合。

### 1.2 接口契约
- `GET /api/v1/latest?metric=weather.temperature&grain=MIN_10`
  - `metric`：必填，空串返回 HTTP 400
  - `grain`：可选，默认 `MIN_10`（大小写不敏感）
- 响应：
  ```json
  {
    "metricId": "weather.temperature",
    "grain": "MIN_10",
    "latestTs": "2026-12-17T02:50:00Z",
    "count": 39,
    "items": [
      {
        "ts": "2026-12-17T02:50:00Z",
        "entityId": "weather_station:Chek Lap Kok",
        "value": 21.7,
        "attrs": {},
        "sourceFileId": "0193d2a0-..."
      }
    ]
  }
  ```
- 实现：`CoreRepository` 使用 PostgreSQL `SELECT DISTINCT ON (entity_id) ... ORDER BY entity_id ASC, ts DESC`。

---

## 2. 5b 前端：`web/` 作品集看板

### 2.1 技术栈与工程结构
- 根目录新增 `web/`（独立 Vite + React 19 + TypeScript + Tailwind CSS + ECharts 工程）。
- 开发期通过 `vite.config.ts` 的 `server.proxy` 将 `/api` 代理至 `http://localhost:8080`，避免后端开放宽泛 CORS。
- 严格 TypeScript 类型（`src/api/types.ts` 对齐 `D08` + `GET /api/v1/latest` 响应格式），`npm run build` 零报错。

### 2.2 第一屏页面设计（City Pulse · 香港城市脉搏）
1. **顶部控制栏**
   - 标题与副标题（City Pulse · Hong Kong Open Data）；
   - 指标切换（从 `/api/v1/metrics` 动态加载，提供友好的中文/英文展示名与单位：气温 `degC`、相对湿度 `%`、平均风速 `km/h`、最大阵风 `km/h`、海平面气压 `hPa`、能见度 `km`）；
   - 时间范围切换：`24h` / `3d` / `7d`（基于当前指标 `latestTs` 往前推算，防止本地停抓时图表全空）；
   - 右侧显示“最新观测时间（HKT `Asia/Hong_Kong`）”与手动刷新按钮。
2. **4 张 KPI 概览卡片**
   - 全港均值（均值 + 单位）；
   - 全港最高（数值 + 站点名）；
   - 全港最低（数值 + 站点名）；
   - 活跃监测站数（当前指标有效站点数）。
3. **主图：ECharts 多站点时序对比折线图**
   - 默认自动选中代表站（优先从当前指标已有站点中匹配 `HK Observatory`、`Chek Lap Kok`、`Sha Tin`、`Tai Mo Shan`、`Central Pier`、`Central`，不足则补前 3 个站点）；
   - 支持自由增删对比站点、底部 `dataZoom` 拖动缩放、自定义 Tooltip（显示 HKT 时间、各站数值、风向 `attrs.wind_direction` 如有、以及原始文件溯源 `sourceFileId` 前 8 位）；
   - 空态 / 加载态 / 接口异常态清晰提示。
4. **全港站点实时排行榜（侧栏或下方表格）**
   - 基于 `/api/v1/latest` 数据，默认按最新值降序（支持切换升/降序与站点搜索过滤）；
   - 显示站点名、最新值、风向（如有）、观测时间（HKT）；
   - 点击任意站点可直接勾选/取消叠加到上方主图，并高亮已选状态。
5. **合规标注**
   - 页脚简洁注明数据来源：DATA.GOV.HK & Hong Kong Observatory（遵守 D00 §11 合规要求）。

### 2.3 验收标准（DoD）
1. 后端：`cd java && ./mvnw verify` 全绿（0 failed / 0 skipped），`ModularityTests`、`CoreIntegrationTests`、`QueryControllerTests`、`QueryIntegrationTests` 全部通过；
2. 前端：`cd web && npm run build`（含 `tsc` 类型检查）通过；
3. 本地联调：后端跑 `local` profile（连接本地已有天气数据的 PG），前端 `npm run dev` 打开页面无控制台报错，6 个指标切换、时间窗口切换、站点点击联动、风向 Tooltip 均正常展示真实数据。
