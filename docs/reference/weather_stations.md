# 气象站 weather_stations

> **当前状态（v0.3，2026-12-17）**：已完成天文台官方坐标核实，在前端先行落地静态坐标参考表 `web/src/data/hkWeatherStations.ts`（65 站 WGS84 经纬度 + 海拔，含 P04-b 联调补录的 `Hong Kong Sea School` / `HKSS`，实库 52/52 站点 100% 命中），用于全港地图点位视角；数据库 `core.entity` 表结构暂不改动，待后续做 PostGIS 空间聚合或跨数据集地理对齐时再写入 `core.entity.geom`。

## 官方坐标来源

1. **香港天文台气候信息服务——气象站资料**：`hko.gov.hk/en/cis/stn.htm`（涵盖人工气象站、自动气象站、自动测风站与浮标，含度分秒经纬度与海拔高度）；
2. **DATA.GOV.HK / CSDI「香港氣象站網絡」**：`hk-hko-rss-network-of-weather-stations-in-hong-kong`（CSDI `hko_rcd_1634995599372_15888`）；
3. **能见度与风速站补录**：西湾河（`SWH`）取自天文台气象网络文档，中环（`Central`）对应中环码头（`CP1`），香港航海学校（`Hong Kong Sea School` / `HKSS`）补录后实现实库 52/52 全覆盖。

## 别名与映射约定

- 后端入库的 `entity_id` 沿用 HKO 英文 CSV 原始站名（如 `weather_station:HK Observatory`、`weather_station:Chek Lap Kok`、`weather_station:Tsing Yi`）；
- 静态参考表通过规范化名称与 `aliases` 字段将 CSV 简称映射到天文台官方全称与站码（如 `HK Observatory` → `HKO`、`Chek Lap Kok` → `HKA`、`Tsuen Wan` → `TWN`）。

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 从 D01 v0.5 §8.2、§10 迁出，首批暂缓建表 |
| v0.2 | 2026-12-17 | 核实天文台官方站点坐标来源，落地前端静态参考表 `web/src/data/hkWeatherStations.ts` 支撑 P04-b 地图点位视角 |
| v0.3 | 2026-12-17 | 修正站点总数为 65 站，补注 `Hong Kong Sea School`（`HKSS`）实现实库 52/52 全覆盖 |
