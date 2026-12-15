# Runs the jar that `./mvnw package` built. compose.yaml builds it from this folder.
FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S -g 10001 app && adduser -S -u 10001 -G app app
USER 10001
WORKDIR /app
COPY target/bridge-service-*-SNAPSHOT.jar app.jar
EXPOSE 8095
HEALTHCHECK --interval=5s --timeout=3s --start-period=30s --retries=12 \
  CMD wget -q -O /dev/null http://localhost:8095/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
