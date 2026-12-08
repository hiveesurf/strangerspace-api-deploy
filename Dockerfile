FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY src src
RUN mvn -q -DskipTests package

# Optional GeoLite2 City database for ad targeting. Supply the free MaxMind licence key as a build secret
# (never a build arg, so it stays out of the image history). Without it the image ships without the file;
# the entrypoint downloads DB-IP City Lite (or GeoLite2 when MAXMIND_LICENSE_KEY is set at runtime).
FROM alpine:3.20 AS geoip
RUN mkdir -p /geoip
RUN --mount=type=secret,id=maxmind_license_key,required=false \
    if [ -s /run/secrets/maxmind_license_key ]; then \
      wget -qO /tmp/geoip.tgz "https://download.maxmind.com/app/geoip_download?edition_id=GeoLite2-City&license_key=$(cat /run/secrets/maxmind_license_key)&suffix=tar.gz" \
      && tar -xzf /tmp/geoip.tgz -C /tmp \
      && find /tmp -name 'GeoLite2-City.mmdb' -exec cp {} /geoip/ \; \
      && rm -rf /tmp/geoip.tgz /tmp/GeoLite2-City_*; \
    fi

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates gzip redis-server \
    && rm -rf /var/lib/apt/lists/*
COPY --from=build /src/target/strangerspace-backend.jar app.jar
COPY --from=geoip /geoip /opt/geoip
COPY scripts/fetch-geoip.sh /app/scripts/fetch-geoip.sh
COPY docker-entrypoint.sh /app/docker-entrypoint.sh
RUN chmod +x /app/scripts/fetch-geoip.sh /app/docker-entrypoint.sh \
    && mkdir -p /data/ads/geoip \
    && if [ -f /opt/geoip/GeoLite2-City.mmdb ]; then \
         cp /opt/geoip/GeoLite2-City.mmdb /data/ads/geoip/city.mmdb; \
       fi
ENV ADS_STORAGE_DIR=/data/ads \
    GEOIP_DB_PATH=/data/ads/geoip/city.mmdb
EXPOSE 8080
ENTRYPOINT ["/app/docker-entrypoint.sh"]
