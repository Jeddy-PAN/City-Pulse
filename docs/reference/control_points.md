# 口岸 control_points

## 1. 为什么需要

同一个口岸在不同数据集里叫法不同，名称还会随时间变化（R01 §2.1）：

| 来源 | 皇岗 | 深圳湾 |
|---|---|---|
| immd.daily_passenger | `Lok Ma Chau`（～2026-10-11）/ `Huanggang` | `Shenzhen Bay` |
| censtatd.visitor（650-80006） | `Huanggang Control Point` | 代码 `SBCP` |
| aahk.flight | — | — （机场 = `HKG`） |

## 2. 实体与别名（草案）

```yaml
control_points:
  - id: CP_HUANGGANG
    name_en: Huanggang Control Point
    name_tc: 皇岗管制站
    district: Yuen Long
    aliases:
      - { dataset: immd.daily_passenger, value: "Lok Ma Chau",  valid_to:   2026-10-11 }
      - { dataset: immd.daily_passenger, value: "Huanggang",    valid_from: 2026-10-12 }
      - { dataset: censtatd.visitor,    value: "Huanggang Control Point" }
  - id: CP_MACAO_FERRY
    name_en: Macao Ferry Terminal
    aliases:
      - { dataset: immd.daily_passenger, value: "Macau Ferry Terminal", valid_to: 2025-12-31 }
      - { dataset: immd.daily_passenger, value: "Macao Ferry Terminal", valid_from: 2026-01-01 }
  - id: CP_AIRPORT
    name_en: Airport
    aliases:
      - { dataset: immd.daily_passenger, value: "Airport" }
      - { dataset: aahk.flight,         value: "HKG" }
```

完整清单编码时整理：immd.daily_passenger 有 18 个原始名称，650-80006 有 17 个口岸（含 `Total`、`River Trade Terminal`）。

## 3. 已确认的实体变化

| 日期 | 实体 | 变化 | 处理 |
|---|---|---|---|
| 2026-10-12 | CP_HUANGGANG | 旧"落马洲/皇岗管制站"改为新皇岗口岸，实行"合作查验、一次放行" | **同一口岸**（原 D01-Q1）：别名按生效期切换，序列连续；在 `dim_event` 记事件 `{ type: control_point_upgrade, entity: CP_HUANGGANG, date: 2026-10-12 }`，用于启用前后对比 |
| 2026-01-01 | CP_MACAO_FERRY | 英文拼写 Macau → Macao | 只是改拼写，新增别名 |

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 从 D01 v0.5 §8.1、§10 迁出 |
| v0.2 | 2026-12-14 | RV02 #4.3：别名字段 `source` 改为 `dataset`（与 D01 §8.2 一致） |
