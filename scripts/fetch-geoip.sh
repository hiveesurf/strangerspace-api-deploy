#!/usr/bin/env sh
# Download a city-level MMDB for ad location targeting.
# Prefers MaxMind GeoLite2 when MAXMIND_LICENSE_KEY is set; otherwise uses the free
# DB-IP City Lite database (compatible with the MaxMind GeoIP2 reader).
set -eu

DEST="${1:-${GEOIP_DB_PATH:-}}"
if [ -z "$DEST" ]; then
  echo "fetch-geoip: set GEOIP_DB_PATH or pass a destination path" >&2
  exit 1
fi

if [ -f "$DEST" ] && [ -s "$DEST" ]; then
  echo "fetch-geoip: already present at $DEST"
  exit 0
fi

mkdir -p "$(dirname "$DEST")"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# Current and previous UTC year-month (portable; dash-safe, no GNU/BSD date -d/-v).
ym_list() {
  y="$(date -u +%Y)"
  # Strip a leading zero so dash arithmetic never treats the month as octal.
  m="$(date -u +%m)"
  m="${m#0}"
  echo "$(printf '%04d-%02d' "$y" "$m")"
  if [ "$m" -eq 1 ]; then
    echo "$(printf '%04d-%02d' "$((y - 1))" 12)"
  else
    echo "$(printf '%04d-%02d' "$y" "$((m - 1))")"
  fi
}

download_maxmind() {
  key="$1"
  echo "fetch-geoip: downloading GeoLite2-City via MaxMind licence key"
  url="https://download.maxmind.com/app/geoip_download?edition_id=GeoLite2-City&license_key=${key}&suffix=tar.gz"
  if ! wget -qO "$TMP/geoip.tgz" "$url" 2>/dev/null && ! curl -fsSL -o "$TMP/geoip.tgz" "$url"; then
    return 1
  fi
  tar -xzf "$TMP/geoip.tgz" -C "$TMP"
  found="$(find "$TMP" -name 'GeoLite2-City.mmdb' | head -n 1)"
  [ -n "$found" ] && [ -s "$found" ] && cp "$found" "$DEST.tmp"
}

download_dbip() {
  for candidate in $(ym_list); do
    url="https://download.db-ip.com/free/dbip-city-lite-${candidate}.mmdb.gz"
    echo "fetch-geoip: downloading DB-IP City Lite ($candidate)"
    if wget -qO "$TMP/dbip.mmdb.gz" "$url" 2>/dev/null || curl -fsSL -o "$TMP/dbip.mmdb.gz" "$url"; then
      gunzip -c "$TMP/dbip.mmdb.gz" > "$DEST.tmp"
      [ -s "$DEST.tmp" ] && return 0
    fi
  done
  return 1
}

ok=0
if [ -n "${MAXMIND_LICENSE_KEY:-}" ]; then
  if download_maxmind "$MAXMIND_LICENSE_KEY"; then
    ok=1
  else
    echo "fetch-geoip: MaxMind download failed; trying DB-IP Lite" >&2
  fi
fi

if [ "$ok" -eq 0 ]; then
  if ! download_dbip; then
    echo "fetch-geoip: no city database available" >&2
    exit 1
  fi
fi

mv "$DEST.tmp" "$DEST"
echo "fetch-geoip: wrote $DEST ($(wc -c < "$DEST" | tr -d ' ') bytes)"
