# prompts：大模型提示词

Java 服务端（`DirectLlmAdapter`，打包时复制进 jar 的 `prompts/`）和 Python AI 服务（构建镜像时复制到 `/app/prompts`）读的是同一份文件，保证两条 AI 路径行为一致（规划 §4.9）。

| 文件 | 用途 | 占位符 |
|---|---|---|
| `recognize-v1.txt` | 随手拍照片识别：判断有没有无障碍障碍、类型、严重等级，只输出 JSON | `{{TYPES}}`：运行时从数据库读出的分类字典 |

- **改提示词就升版本**：新建 `recognize-v2.txt`，同时改 `PromptTemplate.VERSION`（Java）和 `PROMPT_VERSION`（Python）。旧版本保留，上报记录里存了 `ai_prompt_ver`，评测时要能对上（规划 §6.1.2）。
- 输出字段（has_obstacle、confidence、type_code、severity、description）改了的话，Java 的 `AiResultParser` 和 Python 的 `app/parser.py` 要一起改。
