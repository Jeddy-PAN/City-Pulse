# 源站

源站是网络层面的单位：限速、证书、健康状态都按源站管理（D01 §2.1）。

| source_id | 主机 | 限速（保守值） | ETag | Last-Modified | 用于 |
|---|---|---|---|---|---|
| `hko` | data.weather.gov.hk | 1 rps / 并发 2 | ✅（静态 CSV） | ✅ | hko.regional_weather |
| `immd` | www.immd.gov.hk | 0.5 rps / 1 | ❌ | ✅ | immd.daily_passenger |
| `censtatd` | www.censtatd.gov.hk | 0.5 rps / 1 | ❌ | ❌ | censtatd.visitor |
| `aahk` | www.hongkongairport.com | 0.5 rps / 1 | ❌ | ❌ | aahk.flight |
| `datagovhk_archive` | app.data.gov.hk | 1 rps / 2 | ❌ | ❌ | 历史存档 API（所有 backfill=archive 的资源） |
| `datagovhk_ckan` | data.gov.hk | 1 rps / 1 | — | — | CKAN 元数据同步（D01 §4.2） |

- 条件请求能力是 2026-12-11 样本实测；运行时采集层按最近一次响应头自动决定带哪个条件头（D02 §3.1），这张表只用于理解；
- 限速：源站都没有公布限制，取保守值，上线后按 429 和响应变慢再调；
- 开发网络下有的源站会被公司 HTTPS 代理拦截，属于环境问题，见 D09 §2。

## 配置草案

```yaml
sources:
  - { id: hko,               hosts: [data.weather.gov.hk],     rate_limit: { rps: 1,   concurrency: 2 }, tls_profile: default }
  - { id: immd,              hosts: [www.immd.gov.hk],         rate_limit: { rps: 0.5, concurrency: 1 }, tls_profile: default }
  - { id: censtatd,          hosts: [www.censtatd.gov.hk],     rate_limit: { rps: 0.5, concurrency: 1 }, tls_profile: default }
  - { id: aahk,              hosts: [www.hongkongairport.com], rate_limit: { rps: 0.5, concurrency: 1 }, tls_profile: default }
  - { id: datagovhk_archive, hosts: [app.data.gov.hk],         rate_limit: { rps: 1,   concurrency: 2 }, tls_profile: default }
  - { id: datagovhk_ckan,    hosts: [data.gov.hk],             rate_limit: { rps: 1,   concurrency: 1 }, tls_profile: default }
```

## 修订记录

| 版本 | 日期 | 修改 |
|---|---|---|
| v0.1 | 2026-12-11 | 从 D01 v0.5 §7.1、D02 v0.4 §3.1 迁出；新增 `datagovhk_ckan` |
