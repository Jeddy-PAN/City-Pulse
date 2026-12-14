# 数据集档案索引

每个接入（或评估过）的数据集一份档案：`docs/datasets/<dataset_id>.md`。规则见 D00 §0.1，接入流程见 D01 §1.1。

## 档案清单

| dataset_id | 数据集 | 发布机构 | 候选编号 | 状态 | 档案 |
|---|---|---|---|---|---|
| `aahk.flight` | 航班信息 | 机管局 | 11 | 首批 · 设计中 | [aahk.flight.md](aahk.flight.md) |
| `immd.daily_passenger` | 口岸每日出入境人次 | 入境处 | 12 | 首批 · 设计中 | [immd.daily_passenger.md](immd.daily_passenger.md) |
| `hko.regional_weather` | 各区天气（5 个要素） | 天文台 | 13 | 首批 · **active**（已配置） | [hko.regional_weather.md](hko.regional_weather.md) |
| `censtatd.visitor` | 访港旅客 / 港人出境 | 统计处 | 38 | 首批 · 设计中 | [censtatd.visitor.md](censtatd.visitor.md) |

"候选编号"指 2026-12-11 候选清单（`datagovhk-candidates.csv`）里的编号，只用于追溯。

## 评估后未接入

| 候选编号 | 数据集 | 结论 | 依据 |
|---|---|---|---|
| 08 | 陆路口岸等候时间（入境处） | 不接入（2026-12-11） | 取值只有 0 / 99，更像开关闸状态，分析价值低；文件内无时间字段（R01 §1） |

## 档案模板

```markdown
# <dataset_id> <中文名>

| 项目 | 内容 |
|---|---|
| dataset_id | |
| 状态 | draft / active / superseded / retired |
| 发布机构 | |
| CKAN 数据集 | （一个平台数据集可以聚合多个 CKAN 数据集） |
| 数据字典 | |
| 官方更新频率 | |
| 源站 | 见 docs/reference/sources.md |
| 调研依据 | R0x |

## 1. 资源清单
## 2. 分类（shape / publication / access / backfill，各写判断依据）
## 3. 样本观察（标注【事实】/【推断】）
## 4. 采集计划及理由
## 5. 映射要点（给 D04）
## 6. 覆盖范围
## 7. 特殊情况
## 8. 配置草案（YAML，以 datasets/<dataset_id>/ 下的文件为准）
## 9. 待定问题
## 修订记录
```
