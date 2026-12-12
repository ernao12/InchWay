# 盲道偏离：传统视觉基线（FR-H07）

规划 §6.4.2 的“传统 CV 兜底算法”：先用 Python + OpenCV 在实拍视频上标定参数、做事件级测试，再按同样的步骤移植到鸿蒙端（`harmony/entry/src/main/ets/vision/TactileCv.ets`、`DriftSmoother.ets`）。分割模型路线另见规划 §6.4.2 的 D1–D4。

| 文件 | 内容 |
|---|---|
| `tactile_cv.py` | 算法：HSV 阈值 → 3×3 开闭运算 → 形状合格的最大连通域 → 直线拟合 → 居中、偏左、偏右、丢失；`DriftSmoother` 做时间平滑 |
| `eval_field.py` | 抽帧缓存、参数扫描、事件级打分、调试拼图、导出鸿蒙回放片段、在导出片段上复算（和模拟器日志对照） |
| `../reports/tactile/cv-*.json` | 各组参数在两段实拍视频上的结果（只有数字和时间点，没有画面） |

实拍视频（`data/videos/`）只用于测试和演示，不参与训练；视频、抽出的帧和缓存（`build/tactile/`、鸿蒙的 `rawfile/tactile/`）都不入库（铁律 8）。

## 运行

本机不装 Python，在 ai-service 的测试镜像里跑（镜像里有 OpenCV 5.1，能解码 iPhone 的 HEVC 视频）。在仓库根目录执行（Git Bash 要加 `MSYS_NO_PATHCONV=1`）：

```bash
RUN="docker run --rm -v D:/d/InchWay:/repo -w /repo --entrypoint python inchway-ai-service:test ml/tactile/eval_field.py"
$RUN cache --video N01                       # 每秒 5 帧、缩到宽 120，缓存到 build/tactile/（N01 约 1 分钟）
$RUN cache --video S01
$RUN score --video N01 --json ml/reports/tactile/cv-N01.json
$RUN score --video S01 --segments "beige=0-440;yellow=490-622" --json ml/reports/tactile/cv-S01.json
$RUN sweep --video N01 --grid "s_min=40,60;v_min=40,60;offset_threshold=0.3,0.4;max_width_ratio=0.6,0.8,1.0"
$RUN sheet --video N01 --times 126,129,300 --image build/tactile/sheet.jpg   # 原图 + 掩膜 + 拟合直线
```

导出鸿蒙模拟器回放片段（每秒 5 帧、宽 240 的 JPEG，放进 `rawfile/tactile/<片段>/`，重新编译 HAP 后在“盲道引导”页选择）：

```bash
R=harmony/entry/src/main/resources/rawfile/tactile
$RUN export --video N01 --start 100 --end 160 --dir $R/n01-drift --title "夜间：第 1 段向右走偏（原视频 100–160 秒）"
$RUN export --video S01 --start 490 --end 560 --dir $R/s01-yellow --title "白天：灰砖上的黄色盲道（原视频 490–560 秒）"
$RUN replay --dir $R/n01-drift --csv build/tactile/replay-n01-drift.csv    # Python 在同一批 JPEG 上的逐帧结果
```

模拟器上逐帧结果写在日志里（`hdc shell hilog | grep INCHWAY_TACTILE`，格式 `毫秒|状态|偏移|提示|耗时`），可以和 `replay` 的 CSV 逐帧对照。两边的 JPEG 解码器和缩放方式不完全一样，个别帧可能差一档。

## 算法参数和标定

| 步骤 | 规划原文（`PLAN_PARAMS`） | 标定后（默认） |
|---|---|---|
| 缩放 | 160×120 | 宽 120 等比（竖屏 120×213） |
| 黄色阈值 | H 15–35，S、V > 80 | H 15–35，S ≥ 40，V ≥ 60 |
| 连通域 | 下 2/3 的最大连通域 | 外接框高度 ≥ 下 2/3 的 40%、宽度 ≤ 画面 60% 的连通域里最大的 |
| 判定 | 底部偏移，面积 < 3% 丢失 | 同左，偏移阈值 0.4 |
| 平滑 | 连续 5 帧一致才提示，冷却 3 秒 | 偏离连续 5 帧（1 秒）、丢失连续 15 帧（3 秒）；一直偏着每 6 秒再提示；丢失提示至少隔 10 秒 |

标定时看到的情况：

- **夜间（N01）**：路灯把灰砖照成黄褐色，盲道只比路面“黄”一点。126 秒那帧盲道的黄度约 0.20、路面约 0.12（黄度 = ((R+G)/2 − B) / 平均亮度）。规划原文的阈值几乎整段判丢失；阈值放到 S、V ≥ 40 能认出盲道，但整片路面也被当成黄色。
- **形状约束**：照黄的路面会连成很宽的一块，限制宽度后这种帧判为丢失，宁可不提示也不乱提示；误报从每分钟 3.34 次降到 1.53 次。
- **相对黄度（试过，没有采用）**：要求黄度高出画面下 2/3 的中位数一定值。夜里差值太小，阈值稍高就整段丢失（`mode="adaptive"`，结果见下表）。
- **白天（S01）**：前 440 秒是红砖上的米色盲道，饱和度低，规划原文的阈值 95% 判丢失；490 秒以后是灰砖上的鲜黄盲道，标定后的参数 75.5% 判居中。

## 结果

事件级测试：N01 有 3 段队员回报的向右走偏（`data/manifests/field-drift-events.csv`）。走偏开始前 1 秒到结束后 3 秒内出现“偏右”提示算检出；窗口外的偏离提示算误报。S01 没有确认过的走偏事件（181 秒处待确认），所以偏离提示都按误报计。

| 参数 | N01 检出 | 检出延迟（秒） | N01 误报/分钟 | 方向判反 | N01 丢失占比 | S01 误报/分钟 | S01 黄色段居中 | S01 米色段丢失 |
|---|---|---|---|---|---|---|---|---|
| 规划原文 | 1/3 | 0.4 | 1.24 | 0 | 85.5% | 0.48 | 47.7% | 95.2% |
| 放宽（S、V ≥ 40） | 3/3 | 1.2、4.6、2.2 | 3.34 | 1 | 6.8% | — | — | — |
| 相对黄度 | 1/3 | 7.8 | 0.94 | 0 | 89.1% | — | — | — |
| 标定后（颜色阈值默认） | 3/3 | 1.2、4.4、8.0 | 1.53 | 1 | 60.5% | 1.06 | 75.5% | 45.0% |
| **分割模型（YOLO11n-seg，见下一节）** | **3/3** | **0.6、1.6、8.2** | **0.73** | **0** | **24.4%** | **0.68** | **79.4%** | **10.5%** |

结论和局限：

1. 阈值是在 N01 上扫描选出来的，N01 的数字偏乐观；S01 没有参与标定，可以看作独立检验。
2. 颜色阈值每分钟 1 次以上的误报离实用还远，丢失占比也高，所以只作兜底和对照，主方案是分割模型（规划 §6.4.2 的止损闸门：mask mAP50 ≥ 0.6、模拟器单帧 ≤ 150 毫秒、ArkTS 集成跑通）。
3. 只认黄色盲道。米色、灰色、石材盲道和暗光下效果差，界面和语音里都写明了。

## 分割模型（主方案，规划 §6.4.2 D1–D4）

YOLO11n-seg 从 COCO 预训练权重起步，在 TP-Dataset（GRFB-UNet 作者发布的国内场景盲道分割数据集）上训练，导出 ONNX，再用 MindSpore Lite 转换工具转成 `.ms` 放进鸿蒙工程。实拍视频仍然只做测试，不参与训练。

| 文件 | 内容 |
|---|---|
| `../train.Dockerfile` | 训练镜像：PyTorch 2.15 + CUDA 13.2、Ultralytics 8.4.233、onnx、onnxslim、onnxruntime；运行时离线（不自动装包、不上报统计） |
| `prepare_tp.py` | TP-Dataset 的二值掩膜 → YOLO 分割标注（外轮廓多边形）；划分沿用数据集自带的 train / val / predict（作测试集） |
| `train_seg.py` | 训练（输入 320，和端侧推理同一尺度）、验证集和测试集评估、导出 ONNX（竖屏 320×192）、写报告和训练曲线 |
| `seg_model.py` | 推理后处理的 Python 版，逐步对应鸿蒙端 `ModelIO.ets`、`TactileModel.ets`；掩膜交给 `tactile_cv.detect_from_mask`，和颜色阈值共用判定 |
| `../export/onnx_export.py` | 导出 ONNX（opset 12、不含 NMS），记录形状、大小、校验和、本机 CPU 耗时 |
| `../export/convert_ms.sh`、`calib.py` | ONNX → `.ms`；用 benchmark 工具拿 onnxruntime 的输出当标杆，核对转换前后一致 |
| `../tests/test_mirror.py` | Python 版后处理和鸿蒙端单测用同样的假数据核对 |

步骤（仓库根目录，Git Bash 先 `export MSYS_NO_PATHCONV=1`）：

```bash
docker build -f ml/train.Dockerfile -t inchway-train ml
T="docker run --rm -v D:/d/InchWay:/repo -w /repo inchway-train"
G="docker run --rm --gpus all --shm-size=8g -v D:/d/InchWay:/repo -w /repo inchway-train"
# 权重 yolo11n-seg.pt、yolo11n.pt 放 build/weights/；TP-Dataset 解压到 build/datasets/TP-Dataset/
$T python ml/tactile/prepare_tp.py --src build/datasets/TP-Dataset --dst build/datasets/tp-yolo \
   --stats ml/reports/tactile/tp-dataset.json
$G python ml/tactile/train_seg.py --data build/datasets/tp-yolo/data.yaml       # 报告 ml/reports/tactile/seg-train-320.json
# MindSpore Lite 2.7.0 转换工具解压在 build/tools/mindspore-lite-2.7.0-linux-x64/
$T bash ml/export/convert_ms.sh build/models/tactile_seg.onnx \
   harmony/entry/src/main/resources/rawfile/tactile/n01-drift/f0000.jpg
mkdir -p harmony/entry/src/main/resources/rawfile/models && cp build/models/tactile_seg.ms "$_/"
```

和颜色阈值对比（同一套判定和时间平滑，只差在掩膜上）。模型输入宽 192，要另建宽 240 的缓存：

```bash
RUN="docker run --rm -v D:/d/InchWay:/repo -w /repo --entrypoint python inchway-ai-service:test ml/tactile/eval_field.py"
$RUN cache --video N01 --width 240 --out build/tactile-w240
$T python ml/tactile/eval_field.py score --video N01 --out build/tactile-w240 \
   --onnx build/models/tactile_seg.onnx --json ml/reports/tactile/seg-N01.json
$T python ml/tactile/eval_field.py replay --dir harmony/entry/src/main/resources/rawfile/tactile/n01-drift \
   --onnx build/models/tactile_seg.onnx --csv build/tactile/replay-n01-drift-seg.csv   # 和模拟器日志逐帧对照
```

止损闸门：测试集 mask mAP50 ≥ 0.6，且模拟器单帧 ≤ 150 毫秒，且鸿蒙端集成跑通；任一不满足，“盲道引导”页继续默认用颜色阈值（模型文件不存在或加载失败时本来就会自动回退）。

许可：TP-Dataset 所在仓库是 GPL-3.0，数据集本身没写许可条款，只用于本课程的训练和评测，不再分发；Ultralytics 是 AGPL-3.0（规划 §6.4.4）。

### 分割模型的结果（2026-12-11）

| 项目 | 结果 |
|---|---|
| 数据 | TP-Dataset 1,391 张（训练 824、验证 281、测试 285，沿用自带划分；索引里 1 张缺图）；每张都有盲道，没有负样本 |
| 训练 | 本机 RTX 4070，输入 320，100 轮 437 秒（报告 `../reports/tactile/seg-train-320.json`，曲线 `seg-train-320.png`） |
| 测试集 | mask mAP50 **0.794**、mAP50-95 0.615、精确率 0.926、召回率 0.703；box mAP50 0.776。闸门 0.6：**通过** |
| 导出与转换 | ONNX 输入 1×3×320×192，输出 [1, 37, 1260] 和原型 [1, 32, 80, 48]；DFL 的 1×1 卷积换成等价乘加后，MindSpore Lite 2.7.0 转换成功，`.ms` 11.5 MB，和 onnxruntime 的输出余弦相似度 1 |
| 模拟器（HarmonyOS 6.1） | 4 线程每帧平均 146、中位 143、P95 171 毫秒（前处理 16、推理 100、后处理 31）；2 线程时推理 155 毫秒。闸门 150 毫秒：按中位数**通过**，P95 超出 |
| 端侧和 Python 一致性 | 夜间片段 n01-drift 301 帧逐帧状态 301/301 一致，提示时刻一致 |
| 实拍视频事件级 | 见上表：N01 3 段走偏全部检出，误报每分钟 0.73（颜色阈值 1.53），方向判反 0；白天米色盲道段丢失 10.5%（颜色阈值 45.0%） |

说明：

1. 颜色阈值是在 N01 上标定的（结果偏乐观），分割模型没见过这两段视频，对比对模型不利。
2. 实拍视频按 5 帧/秒、宽 240 抽帧给模型（颜色阈值用宽 120 的缓存）；两条路线把掩膜都映射到宽 120 再判定，判定规则和时间平滑完全一样。
3. 第 3 段走偏（队员回报 585–593 秒，向右）两条路线都要 8 秒左右才提示：模型在 584–588 秒多判“偏左”、589–591 秒偏左偏右来回跳，592 秒以后才稳定判“偏右”。原因待核对（可能是转弯处的画面，或回报的时间有出入）。
