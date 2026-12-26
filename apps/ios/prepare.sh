#!/bin/sh
# Makes what the app's project has that isn't in git, and then the project, Crosstune.xcodeproj. The core comes first, with
# bridge/ios.sh, which takes minutes and is only needed again when it changes. It needs XcodeGen and cargo-about.
set -eu
cd "$(dirname "$0")"

python3 ../../scripts/ios/texts.py Generated
(cd ../../bridge && cargo about generate --locked --fail -c ../apps/ios/about.toml ../apps/ios/about.hbs -o ../apps/ios/Generated/licenses.html)
xcodegen generate --quiet
