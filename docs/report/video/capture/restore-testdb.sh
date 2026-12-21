#!/usr/bin/env bash
# 把测试库 inchway_test 恢复到快照（默认 build/demo-video/db/base.dump：造好历史数据、设好视频信誉之后），清空 Redis 1 号库。
# 只动测试库，不碰开发库 inchway。
# 用法（仓库根目录，Git Bash）：先停掉 18090 上的后端，再执行 bash docs/report/video/capture/restore-testdb.sh [快照文件]
# 恢复后启动 backend-video，再用 node docs/report/video/capture/clock.mjs 把演示时钟拨回快照时的演示时间。
set -euo pipefail
cd "$(dirname "$0")/../../../.."
DUMP="${1:-build/demo-video/db/base.dump}"
DC=(docker compose -f deploy/docker-compose.yml --env-file deploy/.env)
if curl -s -o /dev/null --max-time 2 http://localhost:18090/v3/api-docs; then
  echo "18090 上还有后端在跑，先停掉它" >&2
  exit 1
fi
[ -f "$DUMP" ] || { echo "没有快照：$DUMP" >&2; exit 1; }
"${DC[@]}" exec -T postgres psql -U inchway -d postgres -v ON_ERROR_STOP=1 \
  -c "DROP DATABASE IF EXISTS inchway_test WITH (FORCE)" -c "CREATE DATABASE inchway_test"
"${DC[@]}" exec -T postgres pg_restore -U inchway -d inchway_test --no-owner --exit-on-error < "$DUMP"
"${DC[@]}" exec -T redis sh -c 'redis-cli -a "$REDIS_PASSWORD" --no-auth-warning -n 1 FLUSHDB'
echo "测试库已恢复到 $DUMP"
