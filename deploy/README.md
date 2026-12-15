# deploy：本地基础设施

Docker Compose 启动三个基础服务和 Python AI 服务；后端在本机用 jar 运行，`docker-compose.yml` 末尾注释掉的后端和 Nginx 没有启用。

> 从零部署、国内网络、演示准备、备份恢复和排错的完整步骤见《部署运维手册》（`docs/12-部署运维手册.md`）；答辩前用只读的 `node deploy/smoke-check.mjs` 检查一遍。

| 服务 | 镜像 | 本机地址 | 用途 |
|---|---|---|---|
| postgres | `pgrouting/pgrouting:17-3.5-3.8` | `127.0.0.1:15432` | PostgreSQL 17 + PostGIS 3.5 + pgRouting 3.8 |
| redis | `redis:7.4-alpine` | `127.0.0.1:16379` | 缓存、志愿者实时位置（GEO）、限流 |
| rustfs | `rustfs/rustfs:1.0.6` | S3 接口 `127.0.0.1:19000`，控制台 `http://127.0.0.1:19001` | S3 兼容对象存储，存放上报照片 |
| ai-service | 本仓库 `ai-service/Dockerfile` 构建（镜像名 `inchway-ai-service`） | `http://127.0.0.1:18000` | Python AI 服务：多模型识别、人脸打码、pHash；`/health` 查状态 |

> **为什么不是 MinIO**：MinIO 已停止在 Docker Hub 发布社区版镜像（`minio/minio` 仓库已不存在）。RustFS 的 S3 接口与 MinIO 一致，代码只依赖 S3 协议，上云时换成 OSS/COS 也只改配置。

## 前置条件

安装 Docker Desktop（需要 WSL2，安装时按提示开启）。装好后在终端执行 `docker version`，能看到 Server 一栏就说明守护进程在运行。

## 启动与验收（W0）

在仓库根目录执行：

```bash
# 1. 准备环境变量（已经有 deploy/.env 就跳过）
cp deploy/.env.example deploy/.env      # 然后把三个 change-me 密码改掉

# 2. 启动
docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d

# 3. 等三个服务都变成 healthy
docker compose -f deploy/docker-compose.yml --env-file deploy/.env ps

# 4. W0 验收：能输出 PostGIS 和 pgRouting 的版本即通过
docker compose -f deploy/docker-compose.yml --env-file deploy/.env exec postgres \
  psql -U inchway -d inchway -c "SELECT postgis_full_version(), pgr_version();"
```

对象存储要建两个桶：`inchway-raw`（私有，原图）和 `inchway-public`（打码后的公开图）。W2 起由后端启动时自动创建；在那之前用下面的命令建（curl 7.75 及以上支持 S3 签名），也可以在浏览器打开 `http://127.0.0.1:19001`，用 `.env` 里的密钥登录控制台手工创建：

```bash
set -a; . deploy/.env; set +a
for b in "$S3_BUCKET_RAW" "$S3_BUCKET_PUBLIC"; do
  curl -s -o /dev/null -w "$b → HTTP %{http_code}\n" --aws-sigv4 "aws:amz:${S3_REGION}:s3" \
    --user "${S3_ACCESS_KEY}:${S3_SECRET_KEY}" -X PUT "http://127.0.0.1:${S3_API_PORT}/$b"
done
```

**2026-11-25 本机验收结果**：PostgreSQL 17.5、PostGIS 3.5.2、pgRouting 3.8.0，`pgr_dijkstra` 在小图上算对了最短路；Redis 带密码 `ping` 返回 PONG；两个桶已创建。

## 常用操作

```bash
# 停止（保留数据）
docker compose -f deploy/docker-compose.yml --env-file deploy/.env down

# 局域网一键演示（BL-11，含 backend 与 Nginx：18081 管理端、18082 H5，先打包 backend jar 与前端 dist）
docker compose -f deploy/docker-compose.yml --env-file deploy/.env --profile lan up -d --build
# 停掉局域网演示容器（恢复单机开发模式）
docker compose -f deploy/docker-compose.yml --env-file deploy/.env --profile lan stop backend nginx

# 清空全部数据重来（会删除数据库、Redis、对象存储的数据卷，不可恢复）
docker compose -f deploy/docker-compose.yml --env-file deploy/.env down -v

# 看某个服务的日志
docker compose -f deploy/docker-compose.yml --env-file deploy/.env logs -f postgres
```

### 开发库和测试库分开用（2026-12-11 起）

| 用途 | 数据库 | Redis | 后端 | Web 管理端 | H5 | 演示账号密码 |
|---|---|---|---|---|---|---|
| 负责人演示 | `inchway`（开发库） | 0 号库 | 18080（预览配置 `backend`） | 15173 | 15174 | `deploy/.env` 的 `DEMO_PASSWORD` |
| Claude Code 测试 | `inchway_test`（测试库） | 1 号库 | 18090（`backend-testdb`） | 15183（`web-admin-test`） | 15184（`uniapp-h5-test`） | 测试夹具 `AbstractDbTest` 里的密码 |

两套可以同时开，互不影响；后端测试会重建测试库，不碰开发库。演示前只想清空开发库时，**不要用上面的 `down -v`**（会把测试库和对象存储一起删掉），先停开发后端，再执行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File deploy\reset-dev-db.ps1
```

脚本确认后删掉开发库并重建空库、清空 Redis 0 号库（加 `-Force` 跳过确认）。之后重新启动开发后端，Flyway 自动建表、导入试点路网，演示账号按 `DEMO_PASSWORD` 重新创建。已上传到对象存储的照片不删，库清空后不再被引用。

## 注意

- 各服务的端口都只绑定 `127.0.0.1`，局域网里的其他设备连不上。后端在本机运行、默认监听所有网卡，手机和鸿蒙端直接访问后端（模拟器经 `hdc rport` 转发）；Nginx 没有启用，真机上照片显示不出来（`docs/12-部署运维手册.md` 4.8 节）。
- 本机端口默认用 15432、16379，而不是标准的 5432、6379，原因有两个：启用 WSL/Hyper-V 后 Windows 会预留一批端口（本机 5355–5454 被预留，5432 正好在里面，绑定时报 “access permissions” 错误）；本机已经装了 Redis 服务，占着 6379。还有冲突就改 `.env` 里的 `POSTGRES_PORT`、`REDIS_PORT`。查看预留范围：`netsh interface ipv4 show excludedportrange protocol=tcp`。
- 预留范围可能在重启后变化。哪天启动时又报端口不可用，先用上面的命令看一下新的预留范围。
- 两个前端的开发服务器也避开了默认端口：Web 管理端 `15173`、UniApp H5 `15174`（2026-11-27 重启后 Windows 预留了 5141–5340，Vite 默认的 5173 在里面）。
- 后端也从 8080 改到 `18080`（2026-12-02 启动 Docker Desktop 后 Windows 预留了 7998–8097，8080 在里面）。端口可用环境变量 `SERVER_PORT` 改；鸿蒙模拟器用 `hdc rport tcp:8080 tcp:18080`，应用里的地址不用改。
- RustFS 的本机端口 2026-11-26 从 9000/9001 改成了 19000/19001：重启后 Windows 把 8901–9000 划进了预留范围，容器照常显示“healthy”，但端口一栏只有 `9000-9001/tcp`、没有映射到本机，后端连接被拒。**判断方法**：`docker compose ps` 里端口没有 `127.0.0.1:xxxx->` 就是没映射上。
- `initdb/` 里的脚本只在数据卷为空（第一次启动）时执行。改了脚本要生效，需要先 `down -v` 清空数据。
