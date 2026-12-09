FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src src
RUN mvn -q package dependency:copy-dependencies -DincludeScope=runtime -DoutputDirectory=target/dependency

FROM eclipse-temurin:21-jre
RUN useradd --system --create-home --uid 10001 heed \
    && mkdir -p /data \
    && chown heed:heed /data
WORKDIR /app
COPY --from=build /build/target/classes /app/classes
COPY --from=build /build/target/dependency /app/dependency
USER heed
EXPOSE 18765
VOLUME ["/data"]
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD java -cp /app/classes:/app/dependency/* org.dempsay.heed.HealthProbe || exit 1
ENTRYPOINT ["java", "-cp", "/app/classes:/app/dependency/*", "org.dempsay.heed.HeedLauncher"]
