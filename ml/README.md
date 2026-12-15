# ml：评测、仿真与训练

毕设实验的代码与结果都放在这里（规划 §6）。本机不装独立的 Python：调用大模型、跑 lint 在 ai-service 的镜像里；训练、导出、评测和仿真在负责人本机的 conda 环境 `D:\Miniconda3\envs\test`（PyTorch、Ultralytics、ONNX Runtime、scikit-learn）里，用 `python -I -X utf8` 运行。

| 目录 | 内容 | 对应实验 |
|---|---|---|
| `eval/` | 多模态大模型识别评测（实验一）：`wotr_select.py` 从 WOTR 的人工标注框推出预标签、分层抽出 243 张候选（`exp1/candidates.csv`）；`label_server.py` + `label.html` 是本机标注网页（预览配置 label-exp1，人工确认的标签写进 `exp1/labels.jsonl`；隔几天用预览配置 label-exp1-relabel 不看提示重标 50 张，算标注自身一致性）；`exp1_run.py` 在 ai-service 镜像里按线上同样的提示词和打码调用三家模型，原始回复写进 `reports/exp1/`；`exp1_report.py` 对照人工标签算指标、拟合置信度校准、出图（单价和出处在 `exp1/prices.json`）。提示词有两版：线上的 v1 和 12-14 离线实验的 v2（`prompts/recognize-v2.txt`，没有上线）；`exp1_run.py` 可以选提示词版本（`--prompt-version`）、划分（`--split`）、温度（`--temperature`），打开深度思考（`--thinking`），并发调用（`--workers`）。`exp1_compare.py` 对两次运行逐张配对比较（精确 McNemar 检验、自助法置信区间、有无判断的平衡准确率；`--pair` 比两个不同的模型），`exp1_ensemble.py` 离线组合三家的结果，`exp1_vote.py` 把同一模型的多次采样按多数票合成。补充实验都是离线做的，判定标准在跑之前写好，记录在 `exp1/`：`prompt-v2.md`（提示词 v2、豆包 2.1-lite）、`ensemble.md`（三家组合）、`thinking.md`（深度思考）、`bigger-model.md`（更大的模型）、`self-consistency.md`（多次采样投票），都没有上线。`s5_probe.py` 是 S5 预研脚本：同一张照片分别调用各平台，检查格式、记录延迟和 token（用法都见各文件开头） | 实验一（§6.1.5）、S5 |
| `sim/` | 众包仿真（实验二）：`gen_world.py` 生成障碍真值、路过的人和恶意上报（随机数都预先抽好，各方法回放同一份）；`FusionSim.java` 用线上同一份融合引擎 fusion-core 以虚拟时间回放，和 B1–B3 三个基线、五个消融、半衰期设错对比（Java 17 单文件运行，不另建 Maven 模块）；`exp2_report.py` 跑 5 种恶意比例和女巫攻击各 3 个种子，算指标、出图。AI 概率取实验一测试集上的预测 | 实验二（§6.2.9） |
| `eval/exp3_route.py` | 画像路由评测（实验三）：20 组起终点 × 6 种画像 × 3 档障碍逐个请求测试后端，按 SRS 3.18 节的规则独立核对可行性（走不通时用广度优先搜索确认），记录绕行比、避开的障碍和延迟；结果在 `reports/exp3/` | 实验三（§6.3） |
| `tactile/` | 盲道分割：抽帧、训练、导出 ONNX、转换为 MindSpore Lite `.ms`；以及传统 CV 兜底的 Python 原型（用法见 `tactile/README.md`） | §6.4.2 |
| `traffic/` | 红绿灯辅助：灯色判断的 Python 版（对应鸿蒙端 `TrafficLight.ets`），PTL 测试集上逐张评测 | §6.4.3 |
| `export/` | 导出 ONNX、转换 MindSpore Lite `.ms` 并用 benchmark 工具核对转换前后一致 | §6.4.2 D4 |
| `tests/` | Python 版推理后处理和鸿蒙端单测用同样的假数据核对 | — |
| `train.Dockerfile` | 备用：没有上面的 conda 环境时，训练、导出、评测可以用这个镜像（PyTorch + CUDA + Ultralytics） | — |
| `reports/` | 实验结果（JSON + 图），写论文和答辩直接引用 | — |

模型权重、数据集、训练日志不入库（见 `.gitignore`），只在 `reports/` 里保留结果和必要的配置。
