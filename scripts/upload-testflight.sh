#!/bin/bash
# Archives Dive Remote and uploads it to TestFlight. Account details come from .env:
# DEVELOPMENT_TEAM, ASC_KEY_ID, ASC_ISSUER_ID (key file in ~/.private_keys).
set -euo pipefail
cd "$(dirname "$0")/.."
./generate.sh >/dev/null
set -a; . ./.env; set +a
: "${DEVELOPMENT_TEAM:?}" "${ASC_KEY_ID:?}" "${ASC_ISSUER_ID:?}"

out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
auth=(-allowProvisioningUpdates
  -authenticationKeyPath "$HOME/.private_keys/AuthKey_$ASC_KEY_ID.p8"
  -authenticationKeyID "$ASC_KEY_ID" -authenticationKeyIssuerID "$ASC_ISSUER_ID")
build=$(date +%Y%m%d%H%M)

xcodebuild archive -quiet -project DiveRemote.xcodeproj -scheme DiveRemote \
  -destination 'generic/platform=iOS' -archivePath "$out/DiveRemote.xcarchive" \
  CURRENT_PROJECT_VERSION="$build" "${auth[@]}"

cat > "$out/export.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict>
  <key>method</key><string>app-store-connect</string>
  <key>destination</key><string>upload</string>
  <key>teamID</key><string>$DEVELOPMENT_TEAM</string>
</dict></plist>
PLIST
xcodebuild -exportArchive -archivePath "$out/DiveRemote.xcarchive" \
  -exportOptionsPlist "$out/export.plist" -exportPath "$out/export" "${auth[@]}"
echo "Uploaded build $build"
