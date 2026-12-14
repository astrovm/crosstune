#!/usr/bin/env bash
# Runs Gradle in this checkout, then in each --also checkout, with the same arguments.
#
#   each-checkout.sh COUNT DIR... GRADLE_ARGUMENTS...
#
# Every checkout runs whatever fails before it. The exit code is the first failure's.
# Parse the whole run before starting work, so an edit cannot change an active run.
main() {
set -uo pipefail

count=$1
shift
dirs=("$PWD" "${@:1:count}")
shift "$count"
status=0
for dir in "${dirs[@]}"; do
    (cd "$dir" && build "$@")
    code=$?
    ((status != 0 || code == 0)) || status=$code
done
return "$status"

}

build() {
    if [[ ${GRADLE_BOX_SPLIT_CI:-} == 1 ]]; then
        # Shrink the wrapper client JVM, which stays alive while the single-use daemon runs (Issue #936).
        export GRADLE_OPTS="-XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=32m"
        # Under Rosetta Gradle's watcher can fail polling for changes (EINTR).
        # No process here survives to watch for changes between builds.
        set -- --no-watch-fs "$@"
        # Cap the daemon heap, JIT code cache (and thus Rosetta's 128 MiB translation maps), and GC
        # overhead so each stage fits inside a 3 GiB container in a 4 GiB VM on an 8 GiB Mac (Issue #936).
        local build_jvm="-Xmx2048m -XX:+UseSerialGC -XX:MaxHeapFreeRatio=20 -XX:MinHeapFreeRatio=10 -XX:ReservedCodeCacheSize=64m -Dfile.encoding=UTF-8"
        local test_jvm="-Xmx768m -XX:+UseSerialGC -XX:MaxHeapFreeRatio=20 -XX:MinHeapFreeRatio=10 -XX:ReservedCodeCacheSize=48m -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8"
        # Free the compiler, lint and R8 heaps before the next task starts, and separate lint's
        # analyzers so two UAST graphs never share one daemon. Gradle checks what's up to date
        # in the final :app:ci, so new checks join the build automatically.
        # An --also checkout can predate Cast. Build each checkout's own variants.
        local task flavor
        local flavors=("") builds=() tests=()
        if [[ -d app/src/play ]]; then flavors=(Play Foss); fi
        for flavor in "${flavors[@]}"; do
            builds+=("compile${flavor}DebugKotlin" "compile${flavor}DebugUnitTestKotlin"
                     "lintAnalyze${flavor}Debug" "lintAnalyze${flavor}DebugAndroidTest"
                     "lintAnalyze${flavor}DebugUnitTest" "lint${flavor}Debug")
            if [[ $flavor != Foss ]]; then builds+=("assemble${flavor}Debug"); fi
            builds+=("compile${flavor}ReleaseKotlin" "assemble${flavor}Release")
            tests+=("test${flavor}DebugUnitTest")
        done
        for task in "${builds[@]}"; do
            echo "gradle-box: building :app:$task separately before :app:ci (Issue #936)" >&2
            ./gradlew --no-daemon "-Dorg.gradle.jvmargs=$build_jvm" "${@/:app:ci/:app:$task}" || return "$?"
        done
        for task in "${tests[@]}" growthTests; do
            echo "gradle-box: building :app:$task separately before :app:ci (Issue #936)" >&2
            ./gradlew --no-daemon --init-script "$GRADLE_BOX_TEST_INIT" "-Dorg.gradle.jvmargs=$test_jvm" "${@/:app:ci/:app:$task}" || return "$?"
        done
        ./gradlew --no-daemon --init-script "$GRADLE_BOX_TEST_INIT" "-Dorg.gradle.jvmargs=$test_jvm" "$@"
        return "$?"
    fi
    ./gradlew --no-daemon "$@"
}

main "$@"; exit
