#!/bin/bash
# Pairs the connected iPhone with BUA Dive on this Mac. The phone must be unlocked.
#   ./pair-phone.sh          try once
#   ./pair-phone.sh wait     keep trying for 30 minutes
# The output is hidden on purpose: devicectl can print the link, which holds the key.
cd "$(dirname "$0")" || exit 1
[ -f .env ] || { echo "Copy .env.example to .env first." >&2; exit 1; }
set -a; . ./.env; set +a
: "${DIVE_URL:?set it in .env}" "${DIVE_KEY_FILE:?set it in .env}" "${PHONE:?set it in .env}"
KEY=$(cat "$DIVE_KEY_FILE") || exit 1
[ "$1" = wait ] && tries=180 || tries=1
for _ in $(seq $tries); do
  if xcrun devicectl device process launch --device "$PHONE" --payload-url "diveremote://pair?url=$DIVE_URL&key=$KEY" "${BUNDLE_PREFIX:-com.example}.diveremote" >/dev/null 2>&1; then
    echo "Pairing sent to the iPhone."; exit 0
  fi
  [ $tries -gt 1 ] && sleep 10
done
echo "No luck. Unlock the iPhone, keep it near the Mac, and try again." >&2; exit 1
