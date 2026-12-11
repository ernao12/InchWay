#!/usr/bin/env bash
# ONNX → MindSpore Lite .ms（规划 §6.4.2 D4）。转完用同一发行包里的 benchmark 工具在本机 x86 CPU 上：
#   1) 以 onnxruntime 的输出为标杆，核对转换前后输出一致（平均相对误差不超过 0.5%，否则失败）；
#   2) 粗测单帧耗时（2 线程，和鸿蒙端一样；模拟器上的耗时另测）。
# 转换工具用 OpenHarmony 模型转换指南给的 2.7.0 版（只有 Linux x86_64），解压在 build/tools/ 下。
# 在训练镜像里运行（仓库根目录，Git Bash 加 MSYS_NO_PATHCONV=1）：
#   docker run --rm -v D:/d/InchWay:/repo -w /repo inchway-train bash ml/export/convert_ms.sh \
#       build/models/tactile_seg.onnx <一张测试图>
# 产出 build/models/<名字>.ms，再复制到 harmony/entry/src/main/resources/rawfile/models/（不入库，铁律 8）。
set -euo pipefail

ONNX="$1"
IMAGE="$2"
MSL="${MSLITE_HOME:-build/tools/mindspore-lite-2.7.0-linux-x64}"
OUT="${ONNX%.onnx}"

[ -x "$MSL/tools/converter/converter/converter_lite" ] || { echo "没找到转换工具：$MSL"; exit 1; }
LIBS=$(find "$MSL/runtime" "$MSL/tools/converter/lib" -name '*.so*' -printf '%h\n' | sort -u | tr '\n' ':')
export LD_LIBRARY_PATH="${LIBS}${LD_LIBRARY_PATH:-}"

"$MSL/tools/converter/converter/converter_lite" --fmk=ONNX --modelFile="$ONNX" --outputFile="$OUT" \
  --inputDataFormat=NCHW
python ml/export/calib.py --onnx "$ONNX" --image "$IMAGE" --prefix "$OUT"
"$MSL/tools/benchmark/benchmark" --modelFile="$OUT.ms" --inDataFile="$OUT.input.bin" \
  --benchmarkDataFile="$OUT.calib.txt" --accuracyThreshold=0.5 --numThreads=2 --loopCount=20 --warmUpLoopCount=3
ls -l "$OUT.ms"
sha256sum "$OUT.ms"
