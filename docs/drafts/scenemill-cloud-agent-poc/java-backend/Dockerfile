# Registry-blocked hosts can pass a mirror ref, e.g.
# --build-arg SCENEMILL_POC_MAVEN_IMAGE=docker.1ms.run/library/maven:3.9-eclipse-temurin-21-alpine
ARG SCENEMILL_POC_MAVEN_IMAGE=maven:3.9-eclipse-temurin-21-alpine
ARG SCENEMILL_POC_JRE_IMAGE=eclipse-temurin:21-jre-alpine

FROM ${SCENEMILL_POC_MAVEN_IMAGE} AS build
WORKDIR /workspace
COPY pom.xml .
COPY src ./src
RUN mvn -B -DskipTests package

FROM ${SCENEMILL_POC_JRE_IMAGE}
WORKDIR /app
COPY --from=build /workspace/target/*.jar app.jar
EXPOSE 18080
ENTRYPOINT ["java", "-Xms256m", "-Xmx1g", "-jar", "/app/app.jar"]
