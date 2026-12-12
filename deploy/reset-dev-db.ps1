# 清空开发库（inchway）和开发用的 Redis 0 号库，演示前从头来一遍时用。
# 测试库 inchway_test 和 Redis 1 号库（Claude Code 测试用）不动，清完测试照常登录。
#
# 用法（仓库根目录，先停掉开发后端）：
#   powershell -NoProfile -ExecutionPolicy Bypass -File deploy\reset-dev-db.ps1
#   加 -Force 跳过确认
# 清空后重新启动开发后端：Flyway 重新建表、导入试点路网，演示账号按 deploy/.env 里的 DEMO_PASSWORD 重新创建。
# 对象存储（RustFS）里已上传的照片不删：库清空后不再被引用，不影响演示。
param([switch]$Force)

$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
$dc = @('compose', '-f', 'deploy/docker-compose.yml', '--env-file', 'deploy/.env')

$listening = Get-NetTCPConnection -LocalPort 18080 -State Listen -ErrorAction SilentlyContinue
if ($listening -and -not $Force) {
    Write-Warning '18080 端口上有程序在监听（开发后端？）：先停掉它，否则它会连着清空后的库报错。'
    if ((Read-Host '仍然继续？(y/N)') -ne 'y') { exit 1 }
}
if (-not $Force) {
    $answer = Read-Host '将删除开发库 inchway 的全部数据（上报、事件、工单、账号等），不能恢复。输入 yes 继续'
    if ($answer -ne 'yes') { Write-Host '已取消'; exit 1 }
}

docker @dc exec -T postgres psql -U inchway -d postgres -v ON_ERROR_STOP=1 `
    -c 'DROP DATABASE IF EXISTS inchway WITH (FORCE)' -c 'CREATE DATABASE inchway OWNER inchway'
if ($LASTEXITCODE -ne 0) { Write-Error '清空数据库失败：确认 docker compose 的 postgres 在运行' }
docker @dc exec -T redis sh -c 'redis-cli -a "$REDIS_PASSWORD" --no-auth-warning -n 0 FLUSHDB'
if ($LASTEXITCODE -ne 0) { Write-Error '清空 Redis 0 号库失败：确认 docker compose 的 redis 在运行' }

Write-Host '开发库已清空。重新启动开发后端即可：自动建表、导入试点路网、创建演示账号（密码是 deploy/.env 里的 DEMO_PASSWORD）。'
