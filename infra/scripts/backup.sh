#!/usr/bin/env bash
# City Pulse 本地/单机一键备份脚本（D09 §9）
# 用法：bash infra/scripts/backup.sh
# 可选环境变量：
#   BACKUP_ROOT=backups   备份输出根目录（已在 .gitignore）
#   KEEP_BACKUPS=7        自动保留最近 N 份备份
#
# 恢复示例：
#   docker compose -f infra/compose.yaml up -d db
#   docker compose -f infra/compose.yaml exec -T db \
#     pg_restore -U citypulse -d citypulse --clean --if-exists < backups/<timestamp>/citypulse.dump
#   tar -xzf backups/<timestamp>/raw-data.tar.gz -C .
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${REPO_ROOT}"

BACKUP_ROOT="${BACKUP_ROOT:-backups}"
KEEP_BACKUPS="${KEEP_BACKUPS:-7}"
STAMP="$(date +%Y%m%d-%H%M%S)"
TARGET_DIR="${BACKUP_ROOT}/${STAMP}"

mkdir -p "${TARGET_DIR}"

echo "[backup] dumping PostgreSQL database (citypulse) -> ${TARGET_DIR}/citypulse.dump"
docker compose -f infra/compose.yaml exec -T db \
  pg_dump -U citypulse -d citypulse -Fc > "${TARGET_DIR}/citypulse.dump"

if [ -d "data" ] && [ -n "$(ls -A data 2>/dev/null || true)" ]; then
  echo "[backup] archiving raw blob store (data/) -> ${TARGET_DIR}/raw-data.tar.gz"
  tar -czf "${TARGET_DIR}/raw-data.tar.gz" data
else
  echo "[backup] skipping data/ archive (directory empty or missing)"
fi

ls -lh "${TARGET_DIR}"

# 仅保留最近 KEEP_BACKUPS 份时间戳目录
if [ "${KEEP_BACKUPS}" -gt 0 ] 2>/dev/null; then
  OLD_DIRS="$(ls -1dt "${BACKUP_ROOT}"/20* 2>/dev/null | tail -n +$((KEEP_BACKUPS + 1)) || true)"
  if [ -n "${OLD_DIRS}" ]; then
    echo "[backup] pruning old backups (keeping latest ${KEEP_BACKUPS}):"
    echo "${OLD_DIRS}"
    echo "${OLD_DIRS}" | xargs rm -rf
  fi
fi

echo "[backup] done: ${TARGET_DIR}"
