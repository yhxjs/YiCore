FROM ghcr.io/graalvm/jdk-community:25i6-25.0.5.1-ol10-20261124@sha256:14378bc156a0510cdbab171c814bfc5edf560f3a22bfe3f143f3245527740e04
RUN microdnf update -y && microdnf clean all
WORKDIR /app
COPY target/sms-gateway-0.1.0.jar /app/sms-gateway.jar
USER 10001:10001
EXPOSE 9091
ENTRYPOINT ["java", "-Xms32m", "-Xmx128m", "-Djdk.httpserver.maxConnections=128", "-Dsun.net.httpserver.idleInterval=5", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-jar", "/app/sms-gateway.jar"]
