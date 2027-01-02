#!/bin/sh
# Fetches the dictionaries Japanese is read with from Maven Central, where the Android app gets them, into dictionaries/. They're too
# big for Git. The apps ship IPADIC, 33 MB. UniDic, 146 MB, is only for the tests: dictionaries.sh ipadic unidic
set -eu
cd "$(dirname "$0")"
mkdir -p dictionaries

for name in "${@:-ipadic}"; do
    case $name in
        ipadic) sha256=24909fd751c0b439f7af5131b080eb65bc85062f0c4977ca4a71c76abe74e0b6 ;;
        unidic) sha256=f4ed14657ac41752e658cef40f98cfd1ac46772df7d037d4ed698f066930871b ;;
        *) echo "There's no dictionary $name: ipadic or unidic" >&2 && exit 1 ;;
    esac
    if [ -d "dictionaries/$name" ]; then continue; fi
    new=$(mktemp -d "dictionaries/new.XXXXXX")
    trap 'rm -rf "$new"' EXIT
    jar=kuromoji-$name/0.9.0/kuromoji-$name-0.9.0.jar
    curl --fail --silent --show-error --location --retry 3 -o "$new/jar" "https://repo1.maven.org/maven2/com/atilika/kuromoji/$jar"
    if command -v sha256sum > /dev/null; then sum=$(sha256sum < "$new/jar"); else sum=$(shasum -a 256 < "$new/jar"); fi
    if [ "${sum%% *}" != "$sha256" ]; then echo "$jar isn't the one expected" >&2 && exit 1; fi
    mkdir "$new/files"
    files="com/atilika/kuromoji/$name/*.bin"
    # Git for Windows comes without unzip, but Windows has a tar that opens these.
    if command -v unzip > /dev/null; then unzip -q -j "$new/jar" "$files" -d "$new/files"
    else "${SYSTEMROOT:?unzip is missing}/System32/tar.exe" -x -f "$new/jar" -C "$new/files" --strip-components 4 "$files"; fi
    mv "$new/files" "dictionaries/$name"
    rm -rf "$new"
done
