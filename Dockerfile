# ---- build: compile and package with Maven ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q package -DskipTests

# ---- run: JRE only, non-root ----
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --create-home app
COPY --from=build /src/target/spring-llm-gateway-*.jar app.jar
USER app
EXPOSE 8080
# Sized for a 512 MB free instance: fixed heap, serial GC (one core, small heap), capped
# metaspace and thread stacks, so heap + native memory stays well under the container limit.
ENV JAVA_OPTS="-Xms128m -Xmx256m -XX:MaxMetaspaceSize=128m -Xss512k -XX:+UseSerialGC -XX:TieredStopAtLevel=1"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
