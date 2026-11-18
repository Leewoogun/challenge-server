# challenge-server 실행 이미지.
#
# 🔴 이 이미지 안에서는 Gradle 을 돌리지 않는다 — 호스트(Mac 또는 CI)에서 먼저 JAR 를 만든다.
#    ./gradlew :app:bootJar
#    docker build --platform linux/arm64 -t challenge-server:local .
#    JAR 는 아키텍처 무관이라, x86 CI 에서 arm64(t4g) 이미지를 만들어도 COPY 만 하므로 빠르다.
#
# 베이스: Amazon Corretto 17 (Amazon Linux 2023, headless).
#   2026-11-17 OpenJDK 보안 공지(CVE-2026-114938~114946)의 패치가 Corretto 에 가장 먼저 나와
#   Temurin(17.0.21, 미패치)에서 옮겼다. 같은 OpenJDK 소스라 JAR·동작은 그대로다.
#   AL2023 이미지에는 curl(healthcheck)·tzdata 가 이미 있다.
FROM amazoncorretto:17-al2023-headless

ENV TZ=Asia/Seoul

# root 로 돌리지 않는다. 사진 저장 루트(/data/photos)는 볼륨 마운트 지점이므로 소유권을 미리 잡아 둔다.
# UID 를 10001 로 고정하는 이유: 호스트에서 바인드 마운트하는 FCM 키 파일을 이 UID 로 chown 해야 읽힌다.
# shadow-utils: AL2023 이미지에 groupadd/useradd 가 없다.
RUN dnf install -y shadow-utils \
    && groupadd --system --gid 10001 app && useradd --system --uid 10001 --gid app app \
    && mkdir -p /data/photos && chown -R app:app /data \
    && dnf clean all && rm -rf /var/cache/dnf
USER app

WORKDIR /app
COPY app/build/libs/app.jar app.jar

EXPOSE 8080

# 컨테이너 메모리 제한(compose mem_limit)의 75% 를 힙으로. 2GB EC2 에서 Postgres/Redis 와 나눠 쓴다.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
