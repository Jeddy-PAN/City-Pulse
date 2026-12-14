# samples/ — 样本数据

用途：设计阶段用来看清真实文件结构；以后从这里截取小样本，作为解析回归测试的 fixtures（D09 §3.2）。
这里的文件不是生产数据，**只有本 README 入库**，样本文件和 `manifest.json` 都留在本地（D00 §13.2）。

## 怎么拿

```bash
cd <项目根目录>
python3 tools/fetch_samples.py           # 全部（几分钟）
python3 tools/fetch_samples.py live      # 只抓当前文件
python3 tools/fetch_samples.py archive   # 只抓历史存档样本
python3 tools/fetch_samples.py flight    # 只跑航班回溯探测
python3 tools/fetch_samples.py diag      # 诊断各源站的 TLS 证书链
```

每次运行把结果追加进 `manifest.json`（URL、状态码、ETag / Last-Modified、大小、sha256）。
在公司 HTTPS 代理（如 Zscaler）下运行，先按 D09 §2 配好证书，或临时加 `--ca-file <证书>`。

## 本地目录结构

```
samples/
├── 08_cp_waiting/        陆路口岸等候时间（已评估，未接入）
├── 11_flight/            航班 API：四种组合 + 回溯探测 probe/
├── 12_daily_passenger/   口岸每日出入境人次（en / tc）
├── 13_weather/           各区天气：气温、湿度、风、气压、能见度
├── 38_visitor_stats/     访港旅客 650-80001、港人出境 650-80006
└── manifest.json
```

每个数据集下分 `live/`（当前版本）和 `archive/`（存档版本列表 + 日包 / 月包）。

## 调研结论

2026-12-11 首批样本的观察结论见 [R01 首批样本调研](../docs/R01-sample-findings.md)，各数据集的整理结果见 [数据集档案](../docs/datasets/README.md)。
