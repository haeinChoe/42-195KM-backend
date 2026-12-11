FROM eclipse-temurin:17-jdk as build
WORKDIR /workspace/app

# gradle 빌드
COPY settings.gradle .
COPY gradlew .
COPY gradle gradle
COPY gateway/build.gradle gateway/
COPY gateway/src gateway/src

RUN chmod +x gradlew
RUN ./gradlew :gateway:bootJar

FROM eclipse-temurin:17-jre
WORKDIR /app

# 모든 서비스는 서울 시간대로 돈다 (이미지 기본값은 UTC). TZ는 OS(로그, date), user.timezone은 JVM에 적용된다
ENV TZ=Asia/Seoul
COPY --from=build /workspace/app/gateway/build/libs/*.jar app.jar

RUN apt-get update && apt-get install -y curl
ENTRYPOINT ["java", "-jar", "-Duser.timezone=Asia/Seoul", "-Dspring.profiles.active=aws" ,"app.jar"]
