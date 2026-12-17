#!/usr/bin/env sh
set -eu

# 若用户显式传入命令（例如 docker compose run --rm analytics citypulse-analytics list-runs），直接透传执行
if [ "$#" -gt 0 ]; then
  exec "$@"
fi

INTERVAL="${ANALYTICS_INTERVAL_SECONDS:-1800}"
WINDOW="${ANALYTICS_WINDOW:-7d}"

stop_requested=0
handle_signal() {
  echo "[analytics] received stop signal, exiting..."
  stop_requested=1
}
trap handle_signal INT TERM

echo "[analytics] starting periodic worker (window=${WINDOW}, interval=${INTERVAL}s)"

while [ "${stop_requested}" -eq 0 ]; do
  echo "[analytics] running citypulse-analytics run --window ${WINDOW} at $(date -Iseconds)"
  if ! citypulse-analytics run --window "${WINDOW}"; then
    echo "[analytics] run failed; will retry in ${INTERVAL}s" >&2
  fi

  # 分段休眠以便快速响应 SIGTERM/SIGINT
  slept=0
  while [ "${slept}" -lt "${INTERVAL}" ] && [ "${stop_requested}" -eq 0 ]; do
    sleep 5 &
    wait $! || true
    slept=$((slept + 5))
  done
done
