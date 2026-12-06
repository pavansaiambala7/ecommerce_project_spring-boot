# syntax=docker/dockerfile:1.7
# (1.6 or later: ADD --checksum below.)
# Product's image. Built from the repository root, because it needs the parent POM
# and the common module beside this one:
#   docker build -f product-service/Dockerfile -t shopkart/product-service .
#
# The whole reactor is copied, because the parent POM lists every module and
# Maven refuses to start with any of them missing; -pl/-am then builds only
# product-service and what it depends on.

FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
ENV MAVEN_OPTS="-Xmx512m -XX:MaxMetaspaceSize=192m"
COPY . .
# sharing=locked: compose builds images in parallel, and two Maven processes
# writing one cached repository can corrupt a download mid-transfer.
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    mvn -B -q -pl product-service -am package -DskipTests && \
    cp product-service/target/product-service-*.jar /app.jar

FROM eclipse-temurin:17-jre
WORKDIR /app
# Unprivileged: a remote code execution bug should not start with root inside
# the container.
RUN groupadd --system --gid 1001 app && useradd --system --uid 1001 --gid app --home /app app
# The search embedding model, multilingual-e5-small (quantized ONNX). Pinned to
# a revision and checked against its SHA-256, so the build fails rather than
# ship different weights from the ones evaluated. Same files as
# tools/fetch-e5-model.sh; keep the two in step. Its own layer, so a code
# change does not download it again.
ADD --checksum=sha256:f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193 \
    https://huggingface.co/Xenova/multilingual-e5-small/resolve/761b726dd34fb83930e26aab4e9ac3899aa1fa78/onnx/model_quantized.onnx \
    /opt/models/multilingual-e5-small/model_quantized.onnx
ADD --checksum=sha256:0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39 \
    https://huggingface.co/Xenova/multilingual-e5-small/resolve/761b726dd34fb83930e26aab4e9ac3899aa1fa78/tokenizer.json \
    /opt/models/multilingual-e5-small/tokenizer.json
RUN chmod -R a+rX /opt/models
ENV SEARCH_EMBEDDING_E5_DIR=/opt/models/multilingual-e5-small
COPY --from=build --chown=app:app /app.jar app.jar
USER app
ENV SERVER_PORT=8082
EXPOSE 8082
# Readiness, not merely an open port: it answers DOWN while the service's own
# dependencies are unreachable. bash, because /dev/tcp is a bash feature and
# this image's /bin/sh is dash.
HEALTHCHECK --interval=15s --timeout=5s --start-period=90s --retries=5 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/${SERVER_PORT} && printf 'GET /actuator/health/readiness HTTP/1.0\r\n\r\n' >&3 && grep -q '\"status\":\"UP\"' <&3"]
# 512 MB heap, twice the other services: the search embedding model runs in
# this JVM, and ONNX Runtime keeps its own native memory besides, outside this
# limit. SEARCH_RESULTS.md has the measured resident size per model. Five JVMs plus Postgres and Redis on one host is
# what sets the instance size (see README).
ENTRYPOINT ["java", "-Xmx512m", "-XX:+UseSerialGC", "-jar", "app.jar"]
