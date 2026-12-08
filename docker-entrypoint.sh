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

exec java -jar /app/app.jar
