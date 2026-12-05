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
COPY --from=build --chown=app:app /app.jar app.jar
USER app
ENV SERVER_PORT=8082
EXPOSE 8082
# Readiness, not merely an open port: it answers DOWN while the service's own
# dependencies are unreachable. bash, because /dev/tcp is a bash feature and
# this image's /bin/sh is dash.
HEALTHCHECK --interval=15s --timeout=5s --start-period=90s --retries=5 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/${SERVER_PORT} && printf 'GET /actuator/health/readiness HTTP/1.0\r\n\r\n' >&3 && grep -q '\"status\":\"UP\"' <&3"]
# 256 MB per JVM: five of them plus Postgres and Redis on one host is what sets
# the instance size (see README).
ENTRYPOINT ["java", "-Xmx256m", "-XX:+UseSerialGC", "-jar", "app.jar"]
