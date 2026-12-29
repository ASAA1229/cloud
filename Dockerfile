FROM maven:3.10.2-eclipse-temurin-27@sha256:f290c21ed5f807f94c4d9cb4bfd7d73fa2be3b3905ee508130352935eea0e23f AS build
WORKDIR /workspace
COPY pom.xml .
COPY src ./src
# Tests are neither compiled nor run here (CI runs them); codegen.skip skips generating the test-only SDK,
# whose inputs (contracts/, sdk/) are not copied into the image build.
RUN mvn -B -Dmaven.test.skip=true -Dcodegen.skip=true package

# Java 25 is the current LTS runtime (24 is out of support); the app is compiled for Java 21.
FROM eclipse-temurin:25-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a
WORKDIR /app
# Security updates released after the base image was published (SEC-08 gate), and no Pebble: the base image's
# service manager is never used here and carries its own Go runtime vulnerabilities.
RUN apt-get update \
 && DEBIAN_FRONTEND=noninteractive apt-get upgrade -y --no-install-recommends \
 && if dpkg -S /usr/bin/pebble >/dev/null 2>&1; then apt-get purge -y "$(dpkg -S /usr/bin/pebble | cut -d: -f1)"; else rm -f /usr/bin/pebble; fi \
 && apt-get clean && rm -rf /var/lib/apt/lists/*
RUN useradd --system --uid 10001 appuser
COPY --from=build /workspace/target/cloud-console-0.1.0-SNAPSHOT.jar app.jar
USER 10001
EXPOSE 8080
ENTRYPOINT ["java","-jar","/app/app.jar"]
