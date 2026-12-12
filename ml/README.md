# ml：评测、仿真与训练

毕设实验的代码与结果都放在这里（规划 §6）。本机不装 Python：脚本在 Docker 里运行，评测和视频处理用 ai-service 的测试镜像，训练和模型导出用 `train.Dockerfile` 构建的镜像。

| 目录 | 内容 | 对应实验 |
|---|---|---|
| `eval/` | 多模态大模型识别评测（实验一）：`wotr_select.py` 从 WOTR 的人工标注框推出预标签、分层抽出 243 张候选（`exp1/candidates.csv`）；`label_server.py` + `label.html` 是本机标注网页（预览配置 label-exp1，人工确认的标签写进 `exp1/labels.jsonl`；隔几天用预览配置 label-exp1-relabel 不看提示重标 50 张，算标注自身一致性）；`exp1_run.py` 在 ai-service 镜像里按线上同样的提示词和打码调用三家模型，原始回复写进 `reports/exp1/`；`exp1_report.py` 对照人工标签算指标、拟合置信度校准、出图（单价和出处在 `exp1/prices.json`）。时间紧，只跑线上在用的一种提示词（R24 的降级方案）。`s5_probe.py` 是 S5 预研脚本：同一张照片分别调用各平台，检查格式、记录延迟和 token（用法都见各文件开头） | 实验一（§6.1.5）、S5 |
| `sim/` | 众包仿真：生成事件流 → 调用 `fusion-sim`（与生产同一份 Java 融合引擎）→ 算指标、出图 | 实验二（§6.2.9） |
| `routing/` | 画像路由评测：起终点对、绕行比、延迟 | 实验三（§6.3） |
| `tactile/` | 盲道分割：抽帧、训练、导出 ONNX、转换为 MindSpore Lite `.ms`；以及传统 CV 兜底的 Python 原型（用法见 `tactile/README.md`） | §6.4.2 |
| `traffic/` | 红绿灯辅助：灯色判断的 Python 版（对应鸿蒙端 `TrafficLight.ets`），PTL 测试集上逐张评测 | §6.4.3 |
| `export/` | 导出 ONNX、转换 MindSpore Lite `.ms` 并用 benchmark 工具核对转换前后一致 | §6.4.2 D4 |
| `tests/` | Python 版推理后处理和鸿蒙端单测用同样的假数据核对 | — |
| `train.Dockerfile` | 训练、导出、评测用的镜像（PyTorch + CUDA + Ultralytics），本机不装 Python | — |
| `reports/` | 实验结果（JSON + 图），写论文和答辩直接引用 | — |

模型权重、数据集、训练日志不入库（见 `.gitignore`），只在 `reports/` 里保留结果和必要的配置。
