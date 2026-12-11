# 参考数据档案索引

参考数据 = 被多个数据集引用的实体（口岸、站点、源站……）。通用规则见 D01 §8；机器配置在 `datasets/reference/` 和 `datasets/sources.yaml`。

| 档案 | 内容 | 状态 |
|---|---|---|
| [sources.md](sources.md) | 源站：主机、限速、条件请求能力 | 首批 |
| [control_points.md](control_points.md) | 口岸及别名 | 首批 |
| [weather_stations.md](weather_stations.md) | 气象站 | 暂缓 |

## 计划中

| 参考数据 | 用途 | 来源 |
|---|---|---|
| 机场代码（IATA） | 航班出发地 / 目的地 | 外部开放数据 |
| 航空公司代码（ICAO） | 航班 | 外部开放数据 |
| 18 区边界 | 空间对齐 | data.gov.hk 地理数据 |
| 统计处地区分类 | 访港旅客的地区维度 | 数据自带的 `REGION` 代码 |
