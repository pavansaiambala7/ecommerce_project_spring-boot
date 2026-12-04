# One image per service, built from the shared multi-module tree.
#   docker build --build-arg MODULE=order-service -t shopkart/order-service .
#
# The whole reactor is copied rather than one module, because the parent POM
# lists every module and Maven refuses to start with any of them missing.
# -pl/-am then builds only the requested module and what it depends on.

FROM maven:3.9-eclipse-temurin-17 AS build
ARG MODULE
WORKDIR /src
ENV MAVEN_OPTS="-Xmx512m -XX:MaxMetaspaceSize=192m"
COPY . .
# sharing=locked: compose builds images in parallel, and two Maven processes
# writing one cached repository can corrupt a download mid-transfer.
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    mvn -B -q -pl ${MODULE} -am package -DskipTests && \
    cp ${MODULE}/target/${MODULE}-*.jar /app.jar

FROM eclipse-temurin:17-jre
WORKDIR /app
# Unprivileged, as in the monolith's image: a remote code execution bug should
# not start with root inside the container.
RUN groupadd --system --gid 1001 app && useradd --system --uid 1001 --gid app --home /app app
COPY --from=build --chown=app:app /app.jar app.jar
USER app
EXPOSE 8080
# Readiness, not merely an open port: it answers DOWN while the service's own
# database or Redis is unreachable. bash, because /dev/tcp is a bash feature and
# this image's /bin/sh is dash.
HEALTHCHECK --interval=15s --timeout=5s --start-period=90s --retries=5 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/${SERVER_PORT:-8080} && printf 'GET /actuator/health/readiness HTTP/1.0\r\n\r\n' >&3 && grep -q '\"status\":\"UP\"' <&3"]
# 256 MB per JVM: five of them plus Postgres and Redis on one host is what sets
# the instance size (see README).
ENTRYPOINT ["java", "-Xmx256m", "-XX:+UseSerialGC", "-jar", "app.jar"]
