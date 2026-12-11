# 预构建 jar：宿主机执行
#   mvn -pl yicore-server -am package
# build context 为仓库根目录
# GraalVM 25.6.5.1（JDK 25.0.5.1）与 GraalJS 25.6.5.1 配套。
FROM ghcr.io/graalvm/jdk-community:25i6-25.0.5.1-ol10-20261124@sha256:14378bc156a0510cdbab171c814bfc5edf560f3a22bfe3f143f3245527740e04

RUN microdnf update -y \
    && microdnf install -y curl shadow-utils \
    && groupadd --gid 10001 yicore \
    && useradd --uid 10001 --gid 10001 --no-create-home \
       --home-dir /nonexistent --shell /sbin/nologin yicore \
    && mkdir -p /tmp/yicore /var/lib/yicore/finalization \
    && chown 10001:10001 /tmp/yicore /var/lib/yicore/finalization \
    && chmod 0700 /tmp/yicore /var/lib/yicore/finalization \
    && microdnf clean all

WORKDIR /app

# repackage 后的可执行 fat jar（不匹配 *.jar.original）
COPY yicore-server/target/yicore-server-*.jar /app/app.jar
COPY yicore-script-worker/target/yicore-script-worker.jar /app/script-worker.jar

RUN chown root:root /app/app.jar /app/script-worker.jar \
    && chmod 0444 /app/app.jar /app/script-worker.jar

ENV YICORE_RUNTIME_WORKER_JAR=/app/script-worker.jar
# 镜像内未安装 en_US.UTF-8 locale，native.encoding 会退化为 ASCII，
# 导致日志里的中文异常信息全部变成 "?"，因此显式指定标准流编码。
ENV JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=/tmp/yicore"
ENV JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS} -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8"

EXPOSE 8714

USER 10001:10001

# 仅约束 Server；Worker 另由 ProcessCommandFactory 的 -Xmx 限制。
ENTRYPOINT ["java", "-Xms128m", "-Xmx512m", "-jar", "/app/app.jar"]
