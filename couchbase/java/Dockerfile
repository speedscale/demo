# The jar is plain JVM bytecode, so the build stage runs on the build host's architecture for every target.
FROM --platform=$BUILDPLATFORM maven:3.10.2-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml ./
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q package

FROM eclipse-temurin:17.0.21.1_2-jre
RUN useradd --uid 10001 --user-group --no-create-home app
COPY --from=build /src/target/couchbase-java.jar /app/couchbase-java.jar
USER 10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/couchbase-java.jar"]
