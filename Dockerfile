# ─── 1단계: 빌드 ───
FROM eclipse-temurin:17-jdk-jammy AS build
WORKDIR /app

# 의존성 레이어 캐시: 빌드 스크립트만 먼저 복사해서 소스 변경 시 재다운로드 방지
COPY gradlew settings.gradle build.gradle ./
COPY gradle ./gradle
# Windows에서 커밋된 경우 CRLF 제거 + 실행 권한
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew
RUN ./gradlew dependencies --no-daemon > /dev/null 2>&1 || true

COPY src ./src
RUN ./gradlew bootJar --no-daemon -x test

# ─── 2단계: 실행 ───
FROM eclipse-temurin:17-jre-jammy
WORKDIR /app
COPY --from=build /app/build/libs/*.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar", "--spring.profiles.active=benchmark"]
