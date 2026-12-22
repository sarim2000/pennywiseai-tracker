# Build stage (context = repository root so parser-core is included automatically)
FROM --platform=$BUILDPLATFORM gradle:9.8.2-jdk21 AS build

WORKDIR /app

# Build and publish parser-core directly from the repo
COPY parser-core/build.docker.gradle.kts /app/parser-core/build.gradle.kts
COPY parser-core/settings.docker.gradle.kts /app/parser-core/settings.gradle.kts
COPY parser-core/src /app/parser-core/src

WORKDIR /app/parser-core
ENV GRADLE_OPTS="-Xmx1024m -XX:MaxMetaspaceSize=512m"
RUN gradle publishToMavenLocal --no-daemon

# Copy pennywise-web gradle files and source
WORKDIR /app/server
COPY pennywise-web/build.gradle.kts pennywise-web/settings.gradle.kts pennywise-web/gradle.properties ./
COPY pennywise-web/gradle ./gradle
COPY pennywise-web/gradlew pennywise-web/gradlew.bat ./
COPY pennywise-web/server/build.gradle.kts ./server/
COPY pennywise-web/server/src ./server/src
COPY docs/upstream_overlap.json ./server/src/main/resources/upstream-overlap.json

RUN gradle :server:shadowJar --no-daemon

# Runtime stage
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app
COPY --from=build /app/server/server/build/libs/server-all.jar ./app.jar
EXPOSE 8080
CMD ["java", "-jar", "app.jar"]
