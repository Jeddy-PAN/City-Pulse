# syntax=docker/dockerfile:1

FROM eclipse-temurin:25-jdk AS builder
WORKDIR /build

COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B dependency:go-offline

COPY src/ src/
RUN ./mvnw -B package -DskipTests

FROM eclipse-temurin:25-jre
WORKDIR /app

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl tzdata \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system citypulse \
    && useradd --system --gid citypulse --create-home citypulse \
    && mkdir -p /data \
    && chown -R citypulse:citypulse /app /data

COPY --from=builder --chown=citypulse:citypulse /build/target/city-pulse-app-*.jar /app/app.jar

USER citypulse
EXPOSE 8080

ENV TZ=Asia/Hong_Kong \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0"

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
