# syntax=docker/dockerfile:1
# chronopulse-server image. Build it from the repository root, because it needs libs/ too:
#   docker build -f services/chronopulse-server/Dockerfile .
# deploy/docker-compose.yml does that for you.

# Stage 1: build. Has the JDK and Maven; nothing from it ends up in the final image but the jar.
FROM eclipse-temurin:21-jdk AS build
# Optional: an Artifactory remote repository that proxies Maven Central (see deploy/README.md).
ARG MAVEN_MIRROR_URL=
ENV MVNW_REPOURL=${MAVEN_MIRROR_URL} MAVEN_ARGS="-B -q -s /opt/maven-settings.xml"
COPY deploy/build/maven-settings.sh /tmp/
RUN sh /tmp/maven-settings.sh

WORKDIR /src
# The shared jar first, installed into the build's own Maven repository...
COPY libs/chronopulse-api libs/chronopulse-api
RUN --mount=type=cache,target=/root/.m2 cd libs/chronopulse-api && ./mvnw install -DskipTests
# ...then the server, which compiles against it. Tests run in ./build.sh, not here.
COPY services/chronopulse-server services/chronopulse-server
RUN --mount=type=cache,target=/root/.m2 cd services/chronopulse-server \
    && ./mvnw package -DskipTests \
    && cp target/chronopulse-server-*.jar /app.jar

# Stage 2: run. Only a Java runtime and the jar, as a user without root rights.
FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --no-create-home chronopulse
COPY --from=build /app.jar /app/app.jar
USER chronopulse
EXPOSE 8080
# Use up to 75% of the container's memory limit for the heap; stop at once if it runs out.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
