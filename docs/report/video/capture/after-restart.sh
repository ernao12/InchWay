#!/usr/bin/env bash
# 重启 backend-video 之后：等接口就绪，再把演示时钟拨回快照时的时间（参数原样传给 clock.mjs）。
set -euo pipefail
cd "$(dirname "$0")/../../../.."
for i in $(seq 1 90); do
  [ "$(curl -s -o /dev/null -w "%{http_code}" --max-time 2 http://localhost:18090/v3/api-docs)" = 200 ] && break
  sleep 2
done
node docs/report/video/capture/clock.mjs "$@"
