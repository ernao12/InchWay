# 寸步无碍 AI 服务。构建上下文是仓库根目录（要用到共用的 prompts/）：
#   docker build -f ai-service/Dockerfile --target test .      # 只跑代码检查和测试
#   docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d --build ai-service
# 国内构建：--build-arg PIP_INDEX_URL=https://mirrors.aliyun.com/pypi/simple/ --build-arg YUNET_URL=<镜像地址>
# 层的顺序：先装依赖、下载模型，代码在每个阶段的最后才复制。改代码只重建最后几层，不会重新下载依赖。

FROM python:3.12-slim AS deps
ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    PIP_DISABLE_PIP_VERSION_CHECK=1 \
    PROMPTS_DIR=/app/prompts \
    FACE_MODEL=/app/models/face_detection_yunet_2023mar.onnx
ARG PIP_INDEX_URL=https://pypi.org/simple
WORKDIR /app

COPY ai-service/requirements.txt ./
RUN pip install --index-url "$PIP_INDEX_URL" -r requirements.txt

# YuNet 人脸检测模型（OpenCV Zoo，Apache-2.0）：不入库，构建时下载并校验 SHA-256（铁律 8）
ARG YUNET_URL=https://github.com/opencv/opencv_zoo/raw/main/models/face_detection_yunet/face_detection_yunet_2023mar.onnx
# 从网址 ADD 的文件默认权限是 600，非 root 用户读不到，所以显式设成 644。
# 目录要先建好：否则 --chmod=644 也会作用到 ADD 顺带创建的目录上，目录没有执行位就进不去
RUN mkdir -p /app/models
ADD --chmod=644 --checksum=sha256:8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4 \
    ${YUNET_URL} /app/models/face_detection_yunet_2023mar.onnx

# ---- 代码检查与测试：不调用真实大模型（规划 §8.3）。测试依赖装在复制代码之前
FROM deps AS test
ARG PIP_INDEX_URL=https://pypi.org/simple
COPY ai-service/requirements-dev.txt ./
RUN pip install --index-url "$PIP_INDEX_URL" -r requirements-dev.txt
COPY ai-service/pyproject.toml ./
COPY prompts/ /app/prompts/
COPY ai-service/app/ /app/app/
COPY ai-service/tests/ /app/tests/
RUN ruff check app tests && pytest -q

# ---- 运行
FROM deps AS runtime
RUN useradd --create-home --uid 10001 app
USER app
# 以运行用户的身份加载一次人脸模型：权限或文件有问题时在构建阶段就失败
RUN python -c "import cv2, os; cv2.FaceDetectorYN.create(os.environ['FACE_MODEL'], '', (320, 320))"
# 复制进来的文件属于 root、权限 644/755，运行用户只读，正好
COPY prompts/ /app/prompts/
COPY ai-service/app/ /app/app/
EXPOSE 8000
HEALTHCHECK --interval=15s --timeout=3s --start-period=10s --retries=3 \
    CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=2)"
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]
