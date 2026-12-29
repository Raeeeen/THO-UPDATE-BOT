FROM maven:3.9.9-eclipse-temurin-17 AS build

WORKDIR /build
COPY pom.xml .
COPY src ./src
RUN mvn --batch-mode -DskipTests package

FROM eclipse-temurin:17-jre

WORKDIR /app
COPY --from=build /build/target/news-translator-bot-1.0.0.jar /app/news-translator-bot.jar

ENV NEWS_POLL_MINUTES=5 \
    NEWS_STATE_FILE=/data/bot_state.properties \
    STATE_FILE=/data/last_seen.txt

CMD ["java", "-jar", "/app/news-translator-bot.jar"]
