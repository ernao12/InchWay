# 寸步无碍（InchWay）后端运行镜像（BL-11 局域网演示用）
#
# 先在本机构建产物（离线、零额外依赖下载）：
#   cd backend && ./mvnw -DskipTests package
# 再通过 deploy/docker-compose.yml 的 --profile lan 构建并启动。

FROM eclipse-temurin:17-jre-alpine

WORKDIR /app
ENV TZ=Asia/Shanghai \
    PII_KEY_FILE=/var/lib/inchway/pii.key

RUN mkdir -p /var/lib/inchway
COPY inchway-server/target/inchway-server-0.1.0-SNAPSHOT.jar /app/app.jar

EXPOSE 18080

HEALTHCHECK --interval=10s --timeout=5s --retries=12 --start-period=25s \
  CMD wget -qO- http://127.0.0.1:18080/api/v1/obstacle-types > /dev/null || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
