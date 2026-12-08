#!/usr/bin/env sh
# Ensure a GeoIP city database is present, then start the API.
set -eu

GEOIP_DB_PATH="${GEOIP_DB_PATH:-/data/ads/geoip/city.mmdb}"
export GEOIP_DB_PATH

if [ ! -s "$GEOIP_DB_PATH" ]; then
  if /app/scripts/fetch-geoip.sh "$GEOIP_DB_PATH"; then
    :
  else
    echo "geoip: lookup will stay off until a database is available at $GEOIP_DB_PATH" >&2
  fi
fi

# Free single-instance hosts (Render free) often cannot reach managed Key Value.
# REDIS_EMBEDDED=true runs a local Redis bound to loopback for this process only.
if [ "${REDIS_EMBEDDED:-false}" = "true" ]; then
  mkdir -p /tmp/redis
  redis-server --daemonize yes --bind 127.0.0.1 --port 6379 --dir /tmp/redis --save "" --appendonly no
  export REDIS_HOST=127.0.0.1
  export REDIS_PORT=6379
  export REDIS_USERNAME=
  export REDIS_PASSWORD=
  export REDIS_SSL=false
fi

exec java -jar /app/app.jar
