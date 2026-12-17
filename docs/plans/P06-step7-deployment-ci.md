# P06 第 7 步实施计划：全栈容器化部署、GitHub Actions CI 与备份脚本（D09）

| 项目 | 内容 |
|---|---|
| 文档编号 | P06 |
| 日期 | 2026-12-17 |
| 依据 | D00 v0.13、D09 v0.2 |
| 范围 | 全栈 Docker Compose 一键启停（`db` + `app` + `web` + `analytics` 常驻定时）、GitHub Actions CI、PG + Raw 备份脚本 |
| 状态 | 全阶段已完成（P06-a 配置落盘、P06-b 全栈构建与实测一次通过、P06-c Review 与文档收口完成，待提交） |

---

## 0. 阶段与分工

| 阶段 | 负责端 | 内容 | 状态 |
|---|---|---|---|
| **P06-a（配置与文档起草）** | Gemini App | 升级 `docs/D09-deployment-ops.md` v0.2，落盘 `java/web/python` Dockerfile、`application-docker.yaml`、`infra/nginx.conf`、`infra/compose.yaml`、`infra/.env.example`、`infra/scripts/backup.sh`、`.github/workflows/ci.yml` | ✅ 已完成 |
| **P06-b（构建与端到端实测）** | Antigravity App | 实跑全栈 `docker compose --profile full up -d --build`、验证 4 服务健康检查与定时分析、浏览器端到端验收 `http://localhost:8088`、测试 `backup.sh` 与恢复演练、后端 `./mvnw verify` 回归 | ✅ 已完成 |
| **P06-c（Review 与收口）** | Gemini App | 静态 Review 最终改动、更新 `README.md` 与 `SYNC_STATE.md`、交付提交命令 | ✅ Review 通过，待提交 |

---

## 1. 交付文件清单

1. **Docker 镜像构建**：
   - `java/Dockerfile` + `java/.dockerignore`（Temurin 25 JDK 构建 → JRE 运行，非 root 用户，内置 `curl` 健康检查）
   - `java/src/main/resources/application-docker.yaml`（容器专用 profile：`db:5432`、`ingest.enabled=true`、强制 `admin-api=false`）
   - `web/Dockerfile` + `web/.dockerignore`（Node 22 构建 → `nginx:1.27-alpine` 托管）
   - `infra/nginx.conf`（`/api/` 反代 `app:8080`、屏蔽 `/admin/` 与 `/actuator/`、`/healthz` 健康探针、SPA fallback）
   - `python/Dockerfile` + `python/.dockerignore` + `python/docker-entrypoint.sh`（`python:3.13-slim` + `uv`，非 root，支持常驻定时循环与手动命令覆盖）
2. **编排与备份**：
   - `infra/compose.yaml`（默认仍只起 `db`；`--profile full` 一键起 `db` + `app` + `web` + `analytics`）
   - `infra/.env.example`（补充 `CITYPULSE_WEB_PORT`、`ANALYTICS_INTERVAL_SECONDS`、`ANALYTICS_WINDOW`）
   - `infra/scripts/backup.sh`（导出 `pg_dump -Fc` + 打包 `data/` + 自动保留最近 N 份）
   - `.gitignore`（补充 `backups/`，防止本地备份文件误入库）
3. **CI 流水线**：
   - `.github/workflows/ci.yml`（`java`、`web`、`python`、`docker-build` 四个 Job）

---

## 2. Antigravity 验收清单（Definition of Done）

1. **保持开发模式向后兼容**：
   - `docker compose -f infra/compose.yaml config` 无语法错误；
   - 默认 `docker compose -f infra/compose.yaml up -d db` 仍只启动 `db` 容器。
2. **全栈一键构建与健康检查**：
   - 执行 `docker compose -f infra/compose.yaml --profile full up -d --build`；
   - `docker compose -f infra/compose.yaml --profile full ps` 确认 `db`、`app`、`web` 均为 `healthy`，`analytics` 处于 `Up` 状态；
   - 查看 `analytics` 容器日志，确认首轮 `citypulse-analytics run --window 7d` 自动执行成功并进入等待下一次调度状态；
   - 验证一次性覆盖命令可用：`docker compose -f infra/compose.yaml --profile full run --rm analytics citypulse-analytics list-runs`。
3. **通过 Nginx 统一入口做端到端冒烟（`http://localhost:8088`）**：
   - `GET http://localhost:8088/healthz` 返回 `200`；
   - `GET http://localhost:8088/api/v1/metrics` 与 `/api/v1/analytics/uhi` 返回 `200 OK`；
   - `GET http://localhost:8088/actuator/health` 与 `/admin/ingest/run-now` 返回 `404`（Nginx 安全收敛生效）；
   - 浏览器打开 `http://localhost:8088`，4 个视图（全港对比 / 全港地图 / 单站脉搏 / 城市洞察）均无控制台报错且数据正常渲染。
4. **备份脚本实测**：
   - 执行 `bash infra/scripts/backup.sh`，确认生成 `backups/<timestamp>/citypulse.dump`（非空且可被 `pg_restore --list` 解析）及 `raw-data.tar.gz`，且 `git status` 不显示 `backups/`。
5. **回归与清理**：
   - `cd java && ./mvnw verify`（全绿，确保新增 `application-docker.yaml` 不影响任何测试）；
   - 验收完成后关闭 `--profile full` 中不必要的测试容器（可保留 `db` 供日常开发，或按需停掉）。
