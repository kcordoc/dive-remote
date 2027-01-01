#!/bin/bash
# Builds DiveRemote.xcodeproj with the signing team from .env.
cd "$(dirname "$0")" || exit 1
[ -f .env ] || { echo "Copy .env.example to .env first." >&2; exit 1; }
set -a; . ./.env; set +a
export BUNDLE_PREFIX="${BUNDLE_PREFIX:-com.example}"
exec xcodegen generate
