#!/bin/sh
# Packs the app built for both kinds of Mac as Crosstune.app in a .dmg, in target/package. SIGN_AS names the Developer ID
# certificate to sign it with. With none it's only signed for itself, which macOS warns of when it's opened.
set -eu
cd "$(dirname "$0")/../.."
target=${CARGO_TARGET_DIR:-target}
out=$target/package
version=$(sed -n 's/^version = "\(.*\)"/\1/p' Cargo.toml | head -1)
disk=$out/disk
app=$disk/Crosstune.app/Contents
rm -rf "$disk"
mkdir -p "$app/MacOS" "$app/Resources"

lipo -create -output "$app/MacOS/crosstune" "$target/aarch64-apple-darwin/release/crosstune" "$target/x86_64-apple-darwin/release/crosstune"
sed "s/VERSION/$version/" package/macos/Info.plist > "$app/Info.plist"
plutil -lint "$app/Info.plist" package/macos/entitlements.plist
cp icons/icon.icns "$app/Resources/"

if [ -n "${SIGN_AS:-}" ]; then
  codesign --force --options runtime --timestamp --entitlements package/macos/entitlements.plist --sign "$SIGN_AS" "$disk/Crosstune.app"
else
  codesign --force --entitlements package/macos/entitlements.plist --sign - "$disk/Crosstune.app"
fi
codesign --verify --strict --verbose=2 "$disk/Crosstune.app"

ln -s /Applications "$disk/Applications"
# Left to measure the app itself, hdiutil has made the image too small for it, so it's given the size, with 50 MB to spare.
bytes=$(find "$disk" -type f -exec stat -f %z {} + | awk '{ all += $1 } END { print all }')
# macOS can still be looking through the image it was filled in, which hdiutil then can't let go of ("Resource busy"): it tries again.
tries=5
until hdiutil create -volname Crosstune -srcfolder "$disk" -size "$((bytes / 1000000 + 50))m" -format UDZO -ov "$out/Crosstune-$version.dmg"; do
  tries=$((tries - 1))
  if [ "$tries" -eq 0 ]; then exit 1; fi
  sleep 10
done
rm -rf "$disk"
