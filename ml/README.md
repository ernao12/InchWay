# ml：评测、仿真与训练

毕设实验的代码与结果都放在这里（规划 §6）。本机不装 Python：脚本在 Docker 里运行，评测和视频处理用 ai-service 的测试镜像，训练和模型导出用 `train.Dockerfile` 构建的镜像。

| 目录 | 内容 | 对应实验 |
|---|---|---|
| `eval/` | 多模态大模型识别评测：跑 3 个模型 × 3 种提示词，算指标、拟合置信度校准、出图。`s5_probe.py` 是 S5 预研脚本：同一张照片分别调用各平台，检查格式、记录延迟和 token，在 ai-service 镜像里运行（用法见文件开头） | 实验一（§6.1.5）、S5 |
| `sim/` | 众包仿真：生成事件流 → 调用 `fusion-sim`（与生产同一份 Java 融合引擎）→ 算指标、出图 | 实验二（§6.2.9） |
| `routing/` | 画像路由评测：起终点对、绕行比、延迟 | 实验三（§6.3） |
| `tactile/` | 盲道分割：抽帧、训练、导出 ONNX、转换为 MindSpore Lite `.ms`；以及传统 CV 兜底的 Python 原型（用法见 `tactile/README.md`） | §6.4.2 |
| `traffic/` | 红绿灯辅助：灯色判断的 Python 版（对应鸿蒙端 `TrafficLight.ets`），PTL 测试集上逐张评测 | §6.4.3 |
| `export/` | 导出 ONNX、转换 MindSpore Lite `.ms` 并用 benchmark 工具核对转换前后一致 | §6.4.2 D4 |
| `tests/` | Python 版推理后处理和鸿蒙端单测用同样的假数据核对 | — |
| `train.Dockerfile` | 训练、导出、评测用的镜像（PyTorch + CUDA + Ultralytics），本机不装 Python | — |
| `reports/` | 实验结果（JSON + 图），写论文和答辩直接引用 | — |

模型权重、数据集、训练日志不入库（见 `.gitignore`），只在 `reports/` 里保留结果和必要的配置。
