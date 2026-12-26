#!/bin/sh
# Packs target/release/crosstune for Linux: a .deb, with cargo-deb, and an AppImage, with appimagetool. Both go to
# target/package. APPIMAGETOOL names that tool when it isn't on the path, and APPIMAGE_RUNTIME the start of an AppImage,
# which the tool downloads otherwise.
set -eu
cd "$(dirname "$0")/../.."
target=${CARGO_TARGET_DIR:-target}
out=$target/package
version=$(sed -n 's/^version = "\(.*\)"/\1/p' Cargo.toml | head -1)
machine=$(uname -m)
id=cc.crosstune.Crosstune
mkdir -p "$out"

cargo deb --no-build --output "$out/"

# The folder an AppImage unpacks to. The libraries it needs are part of any desktop.
app=$out/AppDir
rm -rf "$app"
install -Dm755 "$target/release/crosstune" "$app/usr/bin/crosstune"
install -Dm644 "package/linux/$id.desktop" "$app/usr/share/applications/$id.desktop"
install -Dm644 "package/linux/$id.metainfo.xml" "$app/usr/share/metainfo/$id.metainfo.xml"
install -Dm644 icons/icon.png "$app/usr/share/icons/hicolor/512x512/apps/$id.png"
ln -s "usr/share/applications/$id.desktop" "$app/$id.desktop"
ln -s "usr/share/icons/hicolor/512x512/apps/$id.png" "$app/$id.png"
ln -s "$id.png" "$app/.DirIcon"
ln -s usr/bin/crosstune "$app/AppRun"
ARCH=$machine "${APPIMAGETOOL:-appimagetool}" --no-appstream ${APPIMAGE_RUNTIME:+--runtime-file "$APPIMAGE_RUNTIME"} "$app" "$out/Crosstune-$version-$machine.AppImage"
rm -rf "$app"
