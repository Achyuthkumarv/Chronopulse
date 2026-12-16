# syntax=docker/dockerfile:1
# telemetry-stream-processor image. Build it from the repository root, because it needs libs/ too:
#   docker build -f services/telemetry-stream-processor/Dockerfile .
# The same two stages as services/chronopulse-server/Dockerfile, which explains each line.

FROM eclipse-temurin:21-jdk AS build
ARG MAVEN_MIRROR_URL=
ENV MVNW_REPOURL=${MAVEN_MIRROR_URL} MAVEN_ARGS="-B -q -s /opt/maven-settings.xml"
COPY deploy/build/maven-settings.sh /tmp/
RUN sh /tmp/maven-settings.sh

WORKDIR /src
COPY libs/chronopulse-api libs/chronopulse-api
RUN --mount=type=cache,target=/root/.m2 cd libs/chronopulse-api && ./mvnw install -DskipTests
COPY services/telemetry-stream-processor services/telemetry-stream-processor
RUN --mount=type=cache,target=/root/.m2 cd services/telemetry-stream-processor \
    && ./mvnw package -DskipTests \
    && cp target/telemetry-stream-processor-*.jar /app.jar

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --no-create-home chronopulse
COPY --from=build /app.jar /app/app.jar
USER chronopulse
EXPOSE 8082
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
