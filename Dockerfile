# syntax=docker/dockerfile:1

# --- build -------------------------------------------------------------------
# The project is compiled inside the image, so `docker build` needs nothing but
# Docker: no local JDK, no prebuilt jar, no Gradle installation.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace

# Wrapper and build description first: this layer is reused until they change.
COPY gradlew gradlew.bat settings.gradle build.gradle ./
COPY gradle/ gradle/
RUN chmod +x gradlew

COPY src/ src/
# Tests run on the host (`./gradlew build`); the image build only assembles the jar.
RUN ./gradlew --no-daemon bootJar -x test

# --- runtime -----------------------------------------------------------------
FROM eclipse-temurin:21-jre-alpine AS runtime

# alpine ships busybox wget, which the healthcheck below uses; no curl needed.
RUN addgroup -S spring && adduser -S spring -G spring
WORKDIR /app

# Runs as an unprivileged user. /app/data is the H2 directory: it is created here so a
# fresh named volume mounted over it inherits the ownership of this directory.
COPY --from=build --chown=spring:spring /workspace/build/libs/*.jar /app/app.jar
RUN mkdir -p /app/data && chown -R spring:spring /app
USER spring:spring

EXPOSE 8080

# Readiness rather than plain health: green only once the context is up and the
# event loop can serve requests.
HEALTHCHECK --interval=30s --timeout=3s --start-period=40s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/actuator/health/readiness > /dev/null || exit 1

# MaxRAMPercentage instead of a fixed -Xmx, so the pool follows the container limit.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
