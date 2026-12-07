# ai-service：寸步无碍 AI 服务

Python 3.12 + FastAPI。随手拍照片的 AI 识别主路径（规划 §4.9），Java 服务端在 `AI_MODE=auto` 时优先调它，失败或熔断时切到 Java 直连。**本机不装 Python，开发、测试、运行都在 Docker 里。**

## 接口

| 接口 | 说明 |
|---|---|
| `POST /v1/recognize` | multipart 表单：`image`（JPEG/PNG，≤10 MB）、`taxonomy`（JSON 数组：code、name、example）、`prompt_version`（当前 `v1`）。返回识别结果、pHash、人脸数、打码图 |
| `GET /health` | 是否模拟模式、大模型是否已配置、人脸模型是否可用 |

处理顺序：按 EXIF 摆正 → 缩到最长边 1280 → 计算 pHash → 人脸打码 → 重新编码为**不带 EXIF** 的 JPEG（手机照片的 EXIF 里有拍摄位置）→ 把打码后的图发给大模型（平台方拿不到人脸）→ 按与 Java 相同的规则解析输出。

响应字段与 Java 的 `PythonAiAdapter`、`AiResultParser` 约定一致：`has_obstacle`、`confidence`、`type_code`、`severity`、`description`、`provider`、`model`，另有 `prompt_version`、`phash`（16 位十六进制，汉明距离 ≤ 8 视为相似）、`faces`（人脸模型不可用时为 null）、`redacted_image`（base64）。

| 情况 | 状态码 |
|---|---|
| 图片不合法、字典为空、提示词版本不一致 | 400 |
| 大模型调用失败或输出无法解析 | 502 |
| 大模型没有配置 | 503 |

## 配置（读 `deploy/.env`，变量名与 Java 共用）

- `AI_DEFAULT_PROVIDER`：qwen / glm / doubao，对应 `QWEN_*`、`GLM_*`、`DOUBAO_*` 的 `BASE_URL`、`API_KEY`、`MODEL`。
- `AI_SERVICE_MOCK=true`：不调用大模型，返回固定结果（provider 为 `python-mock`），没有 Key 时联调用。
- `AI_DISABLE_THINKING`：默认 `true`，调用时关掉深度思考（百炼传 `enable_thinking=false`，智谱和方舟传 `thinking.type=disabled`）。S5 实测开着思考时千问一次要 28 秒、输出越界，见 `docs/spikes/S5-大模型接入.md`。遇到“始终思考”、不支持关闭的模型时配成 `false`。
- 模型（S5）：默认 `QWEN_MODEL=qwen3.5-flash`；备用 `DOUBAO_MODEL=doubao-seed-2-0-lite-260428`，用方舟按量付费的普通 Key 和 `/api/v3` 地址。方舟 Agent Plan 的套餐密钥不能用于本服务（官方条款禁止文本生成模型用于 API 调用）。后端 auto 模式在本服务失败时改用 `AI_BACKUP_PROVIDER` 指定的平台直连。
- 提示词读仓库根目录的 `prompts/`（镜像里在 `/app/prompts`），和 Java 是同一份文件。

## 命令（在仓库根目录执行）

```bash
# 代码检查 + 测试（ruff + pytest，不调用真实大模型）
docker build -f ai-service/Dockerfile --target test .

# 构建并启动服务（本机 http://localhost:18000，接口文档 /docs）
docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d --build ai-service

# 没有 Key 时以模拟模式启动
AI_SERVICE_MOCK=true docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d --build ai-service
```

国内构建镜像时换镜像源：`--build-arg PIP_INDEX_URL=https://mirrors.aliyun.com/pypi/simple/`；GitHub 访问慢时用 `--build-arg YUNET_URL=<镜像地址>`，SHA-256 校验不变。

## 模型文件（不入库，铁律 8）

| 文件 | 来源 | 许可 | SHA-256 |
|---|---|---|---|
| `face_detection_yunet_2023mar.onnx`（232,589 字节） | [OpenCV Zoo](https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet) | Apache-2.0 | `8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4` |

构建镜像时由 Dockerfile 下载并校验。本机 `ai-service/models/` 里有一份副本（已被 git 忽略），只用来在镜像外调试。

## 还没做的

- 车牌打码：规划 §4.2 的兜底是用大模型返回的框在 Java 侧打码，随后续版本加入。
- 打码图和 pHash 回写：Java 侧把 `redacted_image` 存进公开桶、`phash` 写进 `report_media`，随复核模块一起做。
