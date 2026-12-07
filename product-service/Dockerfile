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
# The search embedding model (bge-small-en-v1.5, quantized) is inside the jar.
# The alternative, multilingual-e5-small, is not shipped: it costs about 550 MB
# more memory and measured no better once query understanding was added (see
# SEARCH_RESULTS.md). To run it anyway, mount the files from
# tools/fetch-e5-model.sh and set SEARCH_EMBEDDING_MODEL=multilingual-e5-small-q,
# SEARCH_EMBEDDING_E5_DIR and SEARCH_MAX_VECTOR_DISTANCE=0.16.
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
# limit. SEARCH_RESULTS.md has the measured resident size per model. Five JVMs
# plus Postgres and Redis on one host is what sets the instance size (see README).
ENTRYPOINT ["java", "-Xmx512m", "-XX:+UseSerialGC", "-jar", "app.jar"]
