# syntax=docker/dockerfile:1
# Multi-arch (arm64 + amd64): both base images are official multi-platform images.

# ---- build stage -------------------------------------------------------------
FROM eclipse-temurin:17-jdk AS build
WORKDIR /workspace

# Copy the wrapper and pom first so the dependency layer is cached between builds.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
# Retried: a truncated download from Maven Central once failed the build (local stack check 2026-12-23).
RUN chmod +x mvnw && for i in 1 2 3; do ./mvnw -q -B dependency:go-offline && break; \
      echo "dependency download failed (attempt $i), retrying" >&2; sleep 5; \
      if [ "$i" = 3 ]; then exit 1; fi; done

COPY src/ src/
# Tests need Docker (Testcontainers), which is not available inside a build; CI runs them.
RUN ./mvnw -q -B package -DskipTests -Dspotless.check.skip=true -Djacoco.skip=true \
    && cp target/tomato-live-*.jar app.jar

# ---- runtime stage -----------------------------------------------------------
FROM eclipse-temurin:17-jre AS runtime

# curl is not in the JRE image; the compose healthcheck needs an HTTP client.
# It adds ~5 MB and avoids maintaining a separate Java healthcheck class.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system --gid 10001 tomato \
    && useradd --system --uid 10001 --gid tomato --no-create-home --shell /usr/sbin/nologin tomato

WORKDIR /app
COPY --from=build --chown=tomato:tomato /workspace/app.jar app.jar

USER tomato
EXPOSE 8080

# JAVA_OPTS comes from compose; exec so the JVM is PID 1 and receives SIGTERM (graceful shutdown).
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
