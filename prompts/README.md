# prompts：大模型提示词

Java 服务端（`DirectLlmAdapter`，打包时复制进 jar 的 `prompts/`）和 Python AI 服务（构建镜像时复制到 `/app/prompts`）读的是同一份文件，保证两条 AI 路径行为一致（规划 §4.9）。

| 文件 | 用途 | 占位符 |
|---|---|---|
| `recognize-v1.txt` | 随手拍照片识别：判断有没有无障碍障碍、类型、严重等级，只输出 JSON（**线上在用**） | `{{TYPES}}`：运行时从数据库读出的分类字典 |
| `recognize-v2.txt` | 实验一的补充实验：在 v1 上加入标注规则（先找问题、再对照不算问题的六种情况，易混类型，严重度锚点），结论前多三个检查结果字段。**没有上线**，评测见 `ml/eval/exp1/prompt-v2.md` | 同上 |

- **改提示词就升版本**：新建 `recognize-v2.txt`，同时改 `PromptTemplate.VERSION`（Java）和 `PROMPT_VERSION`（Python）。旧版本保留，上报记录里存了 `ai_prompt_ver`，评测时要能对上（规划 §6.1.2）。
- 输出字段（has_obstacle、confidence、type_code、severity、description）改了的话，Java 的 `AiResultParser` 和 Python 的 `app/parser.py` 要一起改。
- v2 多出的 tactile_check、walkway_check、normal_case 两个解析器都会忽略（按字段名取值），上线时不用改解析器；但要换成按 v2 结果拟合的校准表，v2 的回答分布和 v1 不同。
