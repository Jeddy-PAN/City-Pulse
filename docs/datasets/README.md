# 数据集档案索引

每个接入（或评估过）的数据集一份档案：`docs/datasets/<dataset_id>.md`。规则见 D00 §0.1，接入流程见 D01 §1.1。

> **协作约定**：后续接入任何新数据集，先按下方标准模板起草 `docs/datasets/<dataset_id>.md`（至少明确 §1～§8），定稿后再按文档落盘 YAML 配置、扩展解析/分析逻辑与前端视图；落地完成后将档案状态更新为 `active` 并回写实库/应用层细节。

## 档案清单

| dataset_id | 数据集 | 发布机构 | 候选编号 | 状态 | 档案 |
|---|---|---|---|---|---|
| `hko.regional_weather` | 各区天气（5 个要素） | 天文台 | 13 | 首批 · **active（v1.0 全链路落地）** | [hko.regional_weather.md](hko.regional_weather.md) |
| `immd.daily_passenger` | 口岸每日出入境人次 | 入境处 | 12 | 首批 · **active（v1.0 设计定稿，P07-a 实施中）** | [immd.daily_passenger.md](immd.daily_passenger.md) |
| `aahk.flight` | 航班信息 | 机管局 | 11 | 首批 · 设计中 | [aahk.flight.md](aahk.flight.md) |
| `censtatd.visitor` | 访港旅客 / 港人出境 | 统计处 | 38 | 首批 · 设计中 | [censtatd.visitor.md](censtatd.visitor.md) |

"候选编号"指 2026-12-11 候选清单（`datagovhk-candidates.csv`）里的编号，只用于追溯。

## 评估后未接入

| 候选编号 | 数据集 | 结论 | 依据 |
|---|---|---|---|
| 08 | 陆路口岸等候时间（入境处） | 不接入（2026-12-11） | 取值只有 0 / 99，更像开关闸状态，分析价值低；文件内无时间字段（R01 §1） |

## 全链路数据集档案模板（先设计，后开发）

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

## 1. 资源清单（resource_id、CKAN ID、变体与实际配置位置）
## 2. 分类（shape / publication / access / backfill / revisions，各写判断依据）
## 3. 样本观察（标注【事实】/【推断】：编码、列头、时间格式、缺测、体积、格式漂移）
## 4. 采集与补数策略（日常轮询、变化判断、历史存档补数与限流理由）
## 5. 字段处理与映射契约（对应 datasets/<dataset_id>/mappings/*.yaml：时间解析、实体归一化、缺测、清洗、attrs）
## 6. 核心层数据模型落地（core.metric 指标清单、core.entity 实体编码与参考数据、core.observation 粒度与主键防冲突说明）
## 7. 衍生分析层规则（mart.* 表、Python 作业、分组/阈值/降噪标签与口径）
## 8. 服务层与应用层消费（Query API 典型用法、前端视图与交互、URL 状态与导出字段）
## 9. 覆盖范围与特殊情况
## 10. 落盘配置文件清单（datasets/ 与参考数据路径）
## 11. 待定问题
## 修订记录
```
