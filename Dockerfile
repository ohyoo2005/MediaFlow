# The jar is platform independent, so build natively even for other target architectures.
FROM --platform=$BUILDPLATFORM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /src
ARG VERSION=0.1.0-SNAPSHOT
COPY pom.xml .
COPY core core
COPY server server
RUN mvn -B -q package -DskipTests -Djacoco.skip=true -Dpmd.skip=true -Dcpd.skip=true -Drevision=${VERSION}

FROM eclipse-temurin:25-jre
RUN apt-get update \
 && apt-get install -y --no-install-recommends ffmpeg curl \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /src/server/target/mediaflow.jar .
RUN useradd --system --uid 10001 mediaflow && mkdir data config && chown mediaflow data
USER 10001
# a first `docker compose up -d` needs no configuration file: the token is made and kept in the data volume
ENV MEDIAFLOW_GENERATE_ADMIN_TOKEN=true
EXPOSE 8080
# -k: the certificate names the public host, not the loopback address being checked
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s CMD curl -fsS http://127.0.0.1:8080/actuator/health || curl -fsSk https://127.0.0.1:8443/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-XX:+ExitOnOutOfMemoryError", "-Dorg.sqlite.tmpdir=/app/data", "--enable-native-access=ALL-UNNAMED", "-jar", "mediaflow.jar"]
