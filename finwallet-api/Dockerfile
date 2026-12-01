FROM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /source
COPY pom.xml mvnw ./
COPY .mvn .mvn
RUN ./mvnw -B -ntp -DskipTests dependency:go-offline
COPY src/main src/main
RUN ./mvnw -B -ntp -Dmaven.test.skip=true package \
    && mv target/finwallet-api-*.jar /finwallet.jar

FROM eclipse-temurin:21-jre-jammy AS application
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 finwallet \
    && useradd --uid 10001 --gid 10001 --no-create-home finwallet
WORKDIR /app
COPY --from=build /finwallet.jar /app/finwallet.jar

FROM application AS migrator
RUN apt-get update \
    && apt-get install -y --no-install-recommends postgresql-client \
    && rm -rf /var/lib/apt/lists/*
COPY docker/migrate.sh docker/grant-gateway-runtime.sql scripts/grant-runtime-privileges.sql /app/
USER 10001:10001
ENTRYPOINT ["/bin/sh", "/app/migrate.sh"]

FROM application AS gateway
USER 10001:10001
ENTRYPOINT ["java", "-Dloader.main=finwallet_gateway.GatewayApplication", "-cp", "/app/finwallet.jar", "org.springframework.boot.loader.launch.PropertiesLauncher"]

FROM application AS backend
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/finwallet.jar"]
