# 训练、导出和评测端侧模型用的镜像（规划 §6.4.2 D3–D4、§6.4.3）：PyTorch + CUDA，加 Ultralytics 和 ONNX 工具。
# 本机不装 Python：仓库挂到 /repo 运行，用法见 ml/tactile/README.md 的“分割模型”一节。
#   docker build -f ml/train.Dockerfile -t inchway-train ml
FROM pytorch/pytorch:2.15.0-cuda13.2-cudnn9-runtime

# opencv-python（Ultralytics 的依赖）要用 libGL 和 glib
RUN apt-get update \
    && apt-get install -y --no-install-recommends libgl1 libglib2.0-0 \
    && rm -rf /var/lib/apt/lists/*

RUN pip install --no-cache-dir ultralytics==8.4.233 onnx==1.23.2 onnxslim==0.1.99 onnxruntime==1.32.0

# 运行时不联网：不自动 pip 安装缺的包、不上报使用统计、不自动下载权重和字体（权重事先放进 build/weights/）
ENV YOLO_OFFLINE=1 \
    YOLO_AUTOINSTALL=False \
    YOLO_CONFIG_DIR=/tmp/ultralytics
