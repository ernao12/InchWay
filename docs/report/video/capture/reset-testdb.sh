#!/usr/bin/env bash
# 重建测试库 inchway_test、清空 Redis 1 号库，做法同后端测试的 DbSettings。只动测试库，不碰开发库 inchway。
# 用法（仓库根目录，Git Bash）：先停掉 18090 上的后端，再执行 bash docs/report/video/capture/reset-testdb.sh
set -euo pipefail
cd "$(dirname "$0")/../../../.."
DC=(docker compose -f deploy/docker-compose.yml --env-file deploy/.env)
if curl -s -o /dev/null --max-time 2 http://localhost:18090/v3/api-docs; then
  echo "18090 上还有后端在跑，先停掉它（Flyway 要在空库上重新迁移）" >&2
  exit 1
fi
"${DC[@]}" exec -T postgres psql -U inchway -d postgres -v ON_ERROR_STOP=1 \
  -c "DROP DATABASE IF EXISTS inchway_test WITH (FORCE)" -c "CREATE DATABASE inchway_test"
"${DC[@]}" exec -T redis sh -c 'redis-cli -a "$REDIS_PASSWORD" --no-auth-warning -n 1 FLUSHDB'
echo "测试库和 Redis 1 号库已重建；启动后端时 Flyway 会重新建表、导入试点路网"
