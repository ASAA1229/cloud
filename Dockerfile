FROM maven:3.10.0-eclipse-temurin-27 AS build
WORKDIR /workspace
COPY pom.xml .
COPY src ./src
# Tests are neither compiled nor run here (CI runs them); codegen.skip skips generating the test-only SDK,
# whose inputs (contracts/, sdk/) are not copied into the image build.
RUN mvn -B -Dmaven.test.skip=true -Dcodegen.skip=true package

# Java 25 is the current LTS runtime (24 is out of support); the app is compiled for Java 21.
FROM eclipse-temurin:25-jre
WORKDIR /app
RUN useradd --system --uid 10001 appuser
COPY --from=build /workspace/target/cloud-console-0.1.0-SNAPSHOT.jar app.jar
USER 10001
EXPOSE 8080
ENTRYPOINT ["java","-jar","/app/app.jar"]
