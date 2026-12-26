# syntax=docker/dockerfile:1

# ==============================================================================
# Stage 1: Build executable Spring Boot JAR on Eclipse Temurin 25 JDK (Alpine)
# ==============================================================================
FROM eclipse-temurin:25-jdk-alpine AS builder

WORKDIR /workspace

RUN apk add --no-cache curl unzip

COPY mvnw pom.xml ./
COPY .mvn .mvn

RUN --mount=type=cache,target=/root/.m2 \
    sed -i 's/\r$//' mvnw && chmod +x mvnw \
    && ./mvnw -B -Dmaven.test.skip=true dependency:go-offline

COPY src src

RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -Dmaven.test.skip=true clean package \
    && find target -maxdepth 1 -type f -name '*.jar' ! -name '*.original' -exec cp {} /workspace/app.jar \;

# ==============================================================================
# Stage 2: Minimal non-root JRE 25 runtime (Alpine)
# ==============================================================================
FROM eclipse-temurin:25-jre-alpine AS runtime

WORKDIR /app

RUN addgroup -g 10001 -S appgroup \
    && adduser -u 10001 -S -G appgroup -H -D appuser

COPY --from=builder --chown=10001:10001 /workspace/app.jar /app/app.jar

USER 10001:10001

EXPOSE 8080 8081

HEALTHCHECK --interval=10s --timeout=3s --start-period=30s --retries=3 \
    CMD wget -qO- http://127.0.0.1:8081/actuator/health | grep -q '"UP"' || exit 1

ENTRYPOINT ["java", "-Djdk.serialFilter=!*", "-XX:MaxRAMPercentage=75.0", "-Djava.security.egd=file:/dev/./urandom", "-jar", "/app/app.jar"]
