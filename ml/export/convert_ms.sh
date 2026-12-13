#!/usr/bin/env bash
# ONNX → MindSpore Lite .ms（规划 §6.4.2 D4）。转完用同一发行包里的 benchmark 工具在本机 x86 CPU 上：
#   1) 以 onnxruntime 的输出为标杆，核对转换前后输出一致：余弦相似度 ≥ 0.999，否则失败（不用平均相对误差：
#      类别分数大多接近 0，相对误差会被放大，坐标完全一致时也有 10% 左右）；
#   2) 粗测单帧耗时（2 线程，和鸿蒙端一样；模拟器上的耗时另测）。
# 转换工具用 OpenHarmony 模型转换指南给的 2.7.0 版（只有 Linux x86_64），解压在 build/tools/ 下。
# 两步（仓库根目录，Git Bash 加 MSYS_NO_PATHCONV=1）：
#   1) 有 onnxruntime 的 Python 环境里生成标杆：python ml/export/calib.py --onnx X.onnx --image <测试图> --prefix X
#   2) Linux 容器里转换并核对：
#      docker run --rm -v D:/d/InchWay:/repo -w /repo --entrypoint bash inchway-ai-service:test \
#          ml/export/convert_ms.sh build/models/tactile_seg.onnx
# 产出 build/models/<名字>.ms，再复制到 harmony/entry/src/main/resources/rawfile/models/（不入库，铁律 8）。
set -euo pipefail

ONNX="$1"
MSL="${MSLITE_HOME:-build/tools/mindspore-lite-2.7.0-linux-x64}"
OUT="${ONNX%.onnx}"

[ -x "$MSL/tools/converter/converter/converter_lite" ] || { echo "没找到转换工具：$MSL"; exit 1; }
LIBS=$(find "$MSL/runtime" "$MSL/tools/converter/lib" -name '*.so*' -printf '%h\n' | sort -u | tr '\n' ':')
export LD_LIBRARY_PATH="${LIBS}${LD_LIBRARY_PATH:-}"

"$MSL/tools/converter/converter/converter_lite" --fmk=ONNX --modelFile="$ONNX" --outputFile="$OUT" \
  --inputDataFormat=NCHW
if [ -f "$OUT.input.bin" ] && [ -f "$OUT.calib.txt" ]; then
  "$MSL/tools/benchmark/benchmark" --modelFile="$OUT.ms" --inDataFile="$OUT.input.bin" \
    --benchmarkDataFile="$OUT.calib.txt" --accuracyThreshold=100 --cosineDistanceThreshold=0.999 --numThreads=2 --loopCount=20 --warmUpLoopCount=3
else
  echo "没有 $OUT.input.bin / $OUT.calib.txt：跳过转换前后一致性核对（先运行 calib.py）"
fi
ls -l "$OUT.ms"
sha256sum "$OUT.ms"
