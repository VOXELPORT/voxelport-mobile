#!/usr/bin/env bash
# Publish the built RELEASE APK to everyone: installed copies of the app offer it as an update.
#
#   bash tools/publish-release.sh "What's new in this build"      (Git Bash, from the VoxelPort-Android folder)
#
# It reads versionCode / package / size / SHA-256 from the APK itself, refuses to publish an older build over a newer one, keeps the
# build that was live as android.json.b<N> and voxelport-android.apk.b<N> (to roll back), uploads the APK first and the feed after it
# (atomic renames), then downloads it from the public address and checks the hash. Afterwards run  bash deploy/publish-android.sh
# in the website project to mirror it to voxelport.github.io.
set -euo pipefail
cd "$(dirname "$0")/.."

NOTES="${1:?usage: publish-release.sh \"release notes\"}"
HOST="${DEPLOY_HOST:-root@129.121.170.249}"
KEY="${DEPLOY_KEY:-$HOME/.ssh/voxelport_vps}"
DIR=/opt/voxelport-web/files
SITE=https://voxelport.in
APK="${APK:-app/build/outputs/apk/release/app-release.apk}"
BT="${BUILD_TOOLS:-/c/Users/Trazverse/android-build/sdk/build-tools/35.0.0}"
[ -f "$APK" ] || { echo "no APK at $APK (run ./gradlew assembleRelease)" >&2; exit 1; }

BADGING="$("$BT/aapt2.exe" dump badging "$APK")"
PKG="$(printf '%s' "$BADGING" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")"
CODE="$(printf '%s' "$BADGING" | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p")"
NAME="$(printf '%s' "$BADGING" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")"
[ "$PKG" = "com.voxelport.android" ] || { echo "wrong package: $PKG (the release must be com.voxelport.android)" >&2; exit 1; }
[ -n "$CODE" ] || { echo "could not read versionCode" >&2; exit 1; }
SHA="$(node -e "const c=require('crypto'),f=require('fs');console.log(c.createHash('sha256').update(f.readFileSync(process.argv[1])).digest('hex'))" "$APK")"
SIZE="$(wc -c < "$APK" | tr -d ' ')"

# The signing key must be the one the live build uses, or every installed copy would refuse the update.
LIVE_CERT="$(curl -fsSL "$SITE/dl/voxelport-android.apk" -o /tmp/vp-live.apk && "$BT/apksigner.bat" verify --print-certs /tmp/vp-live.apk 2>&1 | sed -n 's/.*SHA-256 digest: //p' | head -1)"
NEW_CERT="$("$BT/apksigner.bat" verify --print-certs "$APK" 2>&1 | sed -n 's/.*SHA-256 digest: //p' | head -1)"
rm -f /tmp/vp-live.apk
[ -n "$NEW_CERT" ] && [ "$NEW_CERT" = "$LIVE_CERT" ] || { echo "signing key differs from the live build ($NEW_CERT vs $LIVE_CERT)" >&2; exit 1; }

OLD="$(curl -fsS "$SITE/dl/android.json" | node -e "let s='';process.stdin.on('data',d=>s+=d).on('end',()=>console.log(JSON.parse(s).versionCode||0))")"
[ "$CODE" -gt "$OLD" ] || { echo "refusing: build $CODE is not newer than the published $OLD" >&2; exit 1; }

TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
CODE="$CODE" NAME="$NAME" SHA="$SHA" SIZE="$SIZE" NOTES="$NOTES" node -e '
  const e = process.env;
  console.log(JSON.stringify({
    versionCode: Number(e.CODE), versionName: e.NAME,
    url: "/dl/voxelport-android.apk?v=" + e.SHA.slice(0, 8),
    sha256: e.SHA, size: Number(e.SIZE), notes: e.NOTES,
  }, null, 2));' > "$TMP/android.json"

scp -i "$KEY" -q "$APK" "$HOST:$DIR/voxelport-android.apk.new"
scp -i "$KEY" -q "$TMP/android.json" "$HOST:$DIR/android.json.new"
ssh -i "$KEY" "$HOST" "set -e; cd $DIR; [ -f android.json.b$OLD ] || cp -p android.json android.json.b$OLD; [ -f voxelport-android.apk.b$OLD ] || cp -p voxelport-android.apk voxelport-android.apk.b$OLD; chmod 644 voxelport-android.apk.new android.json.new; mv voxelport-android.apk.new voxelport-android.apk; mv android.json.new android.json"

GOT="$(curl -fsSL "$SITE/dl/voxelport-android.apk?v=${SHA:0:8}" | node -e "const c=require('crypto');const h=c.createHash('sha256');process.stdin.on('data',d=>h.update(d)).on('end',()=>console.log(h.digest('hex')))")"
[ "$GOT" = "$SHA" ] || { echo "The published APK does not match (got $GOT). Roll back: restore android.json.b$OLD and voxelport-android.apk.b$OLD in $DIR." >&2; exit 1; }
echo "Published build $CODE ($NAME), $SIZE bytes, sha256 ${SHA:0:12}…  (build $OLD kept as .b$OLD)"
curl -fsS "$SITE/dl/android.json"
