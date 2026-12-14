# RV03 评审请求：P01 第 3 步实施计划（+ 3a 已落地代码）

| 项目 | 内容 |
|---|---|
| 日期 | 2026-12-14 |
| 评审对象 | `docs/plans/P01-step3-ingest-rawstore.md` v0.2（重点 §2 3b、§4 与设计的差异）；3a 已落地代码 `java/src/main/java/hk/citypulse/rawstore/`、`V2__raw.sql` |
| 对照文档 | D02 v0.9、D03 v0.5、D01 v0.9 |
| 输出位置 | `docs/reviews/raw/RV03-agents-output.txt` |

---

## 1. 这一轮要做什么

1. **审 3b 计划能不能照着写出正确的代码**：组件划分、单次执行流程、事务边界、`V3__ops.sql` 的表、测试是否覆盖了关键失败路径。
2. **审 §4 与设计的差异是否站得住**，尤其是 4.1（日常采集不用 ShedLock，靠唯一约束去重）。
3. **抽查 3a 代码与 D03 是否一致**（3b 直接调用它）。可以运行 `cd java && ./mvnw verify`（需要 JDK 25 和 Docker）。

## 2. 不在范围内

- D04～D08（还没写）；R01、RV01、RV02（存档）；
- D02 / D03 规则本身（已评审两轮）。除非你发现 P01 的实施方式会**违反**它们；
- P01 §2.2 列为"不做"的项目（`hash_scope`、partitioned、`degraded`、tc 变体等），除非你认为天气数据集离不开它们。

## 3. 重点审查

### 3.1 去重与调度（P01 §4.1、§2.3）

1. 不用 ShedLock、靠 `idempotency_key`（含 `scheduled_at`）唯一约束去重：在**多实例**、**进程重启**、**时钟偏差**下是否都成立？`Slots` 对齐网格后还有什么漏洞？
2. 应用停机一段时间后重启：是只为当前时刻生成任务，还是会补生成停机期间的任务？哪种是对的（结合 D02 §6.5"挂起期间不积压"）？
3. cron 资源（`immd.daily_passenger` 每天 09:30～12:30 每小时）的 `deadline_at` 和 `stop_after_new_content` 检查，按计划能否正确实现？

### 3.2 执行流程与事务边界（P01 §2.3"一次执行的流程"）

1. 领取（`SKIP LOCKED` → running）、HTTP 请求、`rawstore.land()`（自带事务）、写 `fetch_log` / 水位线 / 源站健康——这几步怎么划分事务？HTTP 请求不应在数据库事务里，计划是否写清楚了？
2. 在"`land()` 已提交、任务状态还没更新"时进程崩溃：`StaleTaskReaper` 把任务放回重试，再抓一次会不会产生错误数据？（提示：重试的 `fetched_at` 不同，看 D03 §4.2 规则 1。）
3. `StaleTaskReaper` 的 5 分钟阈值与读取超时（D02 §8.1：普通 60 秒、存档大包 300 秒）是否冲突？
4. 水位线（ETag / Last-Modified）什么时候更新？原始层返回 `CONFLICT` 或 `quarantined` 时要不要更新？

### 3.3 结果分类与熔断（P01 §2.2、§2.3 `classify/`、`health/`）

1. `ResultClassifier` 的输入（异常类型、状态码、校验结果）能否覆盖 D02 §6.1 的全部结果类型？JDK HttpClient 抛出的异常（`HttpTimeoutException`、`ConnectException`、`SSLHandshakeException`、`UnresolvedAddressException` 等）分别该归到哪类？
2. 探针用 `HEAD`：源站不支持 HEAD（返回 405）时会不会被误判为仍然 down？
3. `healthy` / `down` 两状态 + "连续失败计数"：计数在什么情况下清零？

### 3.4 并发与资源

1. 执行器用虚拟线程：连接池（HikariCP 默认 10）、源站信号量、`SKIP LOCKED` 领取批量大小之间会不会出现线程都在等连接的情况？
2. `SourceLimiter` 是进程内的：多实例时限速会翻倍，计划是否需要说明？

### 3.5 测试（P01 §2.5）

1. 测试启动前生成临时注册表、源站指向 `localhost` 的 JDK HttpServer：与 `CatalogStore` 在 bean 创建时加载的方式是否兼容？
2. 有没有关键路径没测到？

### 3.6 3a 代码抽查

1. `RawStoreService.land()` 与 D03 §4.2 / §4.5 是否一致（规则顺序、拆分的 c₋ / c₊ 严格不等、p′ 的字段）？
2. `RawRepository.versions()` 用 `lead()` 计算有效区间的 SQL 是否正确？
3. `ensureBlob` 先写对象再插 `raw.blob`：并发两个相同内容时的行为是否正确？
4. 时间截断到微秒（`Times.micros`）是否在所有入口都做了？

### 3.7 3c 计划（P01 §3，简审）

只看两点：`landBundle` 放在 rawstore、`ContentInspector` 由 ingest 实现的方向是否与 3a 的代码结构相容；用 `samples/` 截取 fixture 的做法是否可行（文件大小、是否入库）。

## 4. 输出格式

每条意见：

```
### <编号>  <一句话标题>
- 位置：<文档 §节 或 文件:行>
- 级别：必须改 / 建议改 / 疑问
- 依据：<引用原文、代码，或复现方法>
- 建议：<具体怎么改>
```

最后单独一节"§4 差异逐条结论"：4.1～4.4 各给"同意 / 有条件同意（写条件）/ 不同意（写理由）"。

**请不要修改仓库里的文件。**
