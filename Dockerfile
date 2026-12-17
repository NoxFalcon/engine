FROM eclipse-temurin:25-jdk AS builder

WORKDIR /workspace

COPY gradlew gradlew.bat build.gradle.kts settings.gradle.kts ./
COPY gradle gradle
COPY proto proto
COPY src src

RUN chmod +x gradlew \
    && ./gradlew bootJar -x test --no-daemon \
    && find build/libs -maxdepth 1 -name '*.jar' ! -name '*-plain.jar' -exec cp {} /workspace/engine.jar \;

FROM eclipse-temurin:25-jre

RUN groupadd --system noxfalcon \
    && useradd --system --gid noxfalcon --home-dir /data/noxfalcon --create-home noxfalcon

WORKDIR /app
COPY --from=builder /workspace/engine.jar /app/engine.jar

ENV NOXFALCON_HOME=/data/noxfalcon \
    NOXFALCON_ENV=prod

VOLUME ["/data/noxfalcon"]
EXPOSE 8080

USER noxfalcon

ENTRYPOINT ["java", "-jar", "/app/engine.jar"]
