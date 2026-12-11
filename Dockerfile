# syntax=docker/dockerfile:1

# ---- 빌드: bootJar를 만들고 Spring Boot 레이어로 분리한다 ----
FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /workspace

# 의존성이 바뀌지 않으면 이 레이어까지 캐시를 재사용한다.
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon dependencies > /dev/null

COPY src src
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon bootJar \
 && cp "$(ls build/libs/*.jar | grep -v -- '-plain.jar$')" app.jar \
 && java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

# ---- 실행: JRE만 포함하고 root가 아닌 사용자로 실행한다 ----
FROM eclipse-temurin:21-jre-noble
WORKDIR /app

RUN groupadd --system app && useradd --system --gid app --no-create-home app

# 변경이 적은 레이어부터 복사해 배포 시 바뀐 레이어만 올라가게 한다.
COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./

USER app

# Cloud Run은 PORT를 주입한다. application.yaml의 기본값은 8080이다.
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"

ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
