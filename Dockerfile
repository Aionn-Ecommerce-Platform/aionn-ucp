# syntax=docker/dockerfile:1.7

FROM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /workspace

ARG GITHUB_ACTOR
COPY gradlew gradlew.bat settings.gradle build.gradle gradle.properties ./
COPY gradle gradle
COPY src src
RUN --mount=type=secret,id=github_token \
    --mount=type=cache,target=/root/.gradle \
    GITHUB_ACTOR="${GITHUB_ACTOR}" \
    GITHUB_TOKEN="$(cat /run/secrets/github_token)" \
    ./gradlew bootJar --no-daemon \
    && cp build/libs/*.jar /workspace/ucp.jar

FROM eclipse-temurin:21-jre-alpine AS runtime
RUN apk add --no-cache curl \
    && addgroup -S -g 10001 aionn \
    && adduser -S -D -H -u 10001 -G aionn aionn

WORKDIR /app
COPY --from=build /workspace/ucp.jar /app/ucp.jar

USER 10001:10001
EXPOSE 8081

ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError" \
    SERVER_PORT=8081

HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD curl --fail --silent "http://127.0.0.1:8081${MANAGEMENT_ENDPOINTS_WEB_BASE_PATH:-/actuator}/health/readiness" || exit 1

ENTRYPOINT ["java", "-jar", "/app/ucp.jar"]
