#!/usr/bin/env bash
# Runs ./gradlew for this checkout in a container, in turn with every other checkout on this machine.
#
#   scripts/gradle-box/gradle-box.sh :app:testDebugUnitTest --tests '*LyricsFinderTest*'
#   scripts/gradle-box/gradle-box.sh --also=/path/to/other/checkout :app:songCheck ...
#
# --also=DIR, before the rest, runs the same Gradle command in another checkout of this repository too, after this
# one, in the same box and slot: it waits in line once. The box sees DIR as well. The exit code is the first that failed.
#
# The container sees this checkout, the Android SDK read-only and the debug key, and not the rest
# of $HOME. Git comes from the image (the JDK's image plus Git), so whisper.cpp can read its
# commit on Linux and on a Mac. Builds wait in line for memory, first come first served, and say how many
# are ahead: waiting is normal, not a hang. Builds that share a checkout, including --also, wait for each other.
# Distinct checkouts can run together. Each build takes a slot, which keeps its Gradle home, so a
# new worktree downloads nothing again.
#
# The first build to succeed keeps its downloads in seed/, which every later build reads, read-only,
# through Gradle's GRADLE_RO_DEP_CACHE, so a slot starting empty downloads only what's new since. To
# refresh it after many new dependencies: delete seed/ with no build running, and the next build that
# succeeds makes it again.
#
# All builds in this queue share half the host's RAM. GRADLE_BOX_MEMORY asks for whole GiB per
# build (default 16). A request over budget runs alone at the cap. :app:ci holds about
# 13 GiB at its peak. Below 15 GiB only one test process runs at a time. A few test classes
# (--tests) hold up to 6 GiB, so 7 is enough. On a 32 GiB host two such builds fit together.
# Each gets its share of the CPUs. GRADLE_BOX_SLOTS can lower how many run at once.
#
# A machine out of memory stalls a build so long that a test times out and looks broken (Issue #852).
# So a build waits to start while every task on the machine waited on memory for more than
# GRADLE_BOX_STALL_LIMIT percent (10 by default) of the last 10 s, and says when the machine stalled
# on memory during the build. Linux tells this in /proc/pressure/memory; a Mac doesn't, and builds as
# before. GRADLE_BOX_PRESSURE reads another file, for the tests.
#
# GRADLE_BOX_CPUS can lower the CPUs a build gets, never raise them, and GRADLE_BOX_MEMORY_HIGH, in
# GiB, slows a build down once it holds that much, as the kernel takes pages back. Both show how a test
# does on a busy machine, without making the machine busy. Neither changes the slots.
#
# On a Mac start the VM first (`podman machine start`). Builds share its CPUs and the smaller of
# its memory and half the Mac's RAM. The Mac's own bash works. Locks use python3.
#
# On Apple Silicon the box builds and runs a Linux amd64 image, for Robolectric. Point GRADLE_BOX_ANDROID_HOME
# at an Android SDK of its own with Linux tools: fill it with sdkmanager and REPO_OS_OVERRIDE=linux. With it
# empty, the box reads ANDROID_HOME. On a Mac, or with GRADLE_BOX_ANDROID_HOME set, the container uses that
# SDK and its default NDK and CMake paths; Android Studio still reads the checkout's own local.properties.
# Emulated, the box runs several times slower, a full :app:ci for hours, so the growth tests (Growth.kt)
# measure how much slower the JVM runs and give the threads beside a reading that much more processor time.
# Rosetta runs it about 4 times faster than qemu (Issue #936), and the box says when it runs through qemu. Podman 6
# makes a libkrun machine by default, which has no Rosetta: make one with `podman machine init --provider applehv NAME`,
# and set `rosetta = true` under `[machine]` in containers.conf, which podman reads each time the machine starts.
# A machine made beside another is the one the box uses with CONTAINER_CONNECTION=NAME. Builds through different
# connections share this queue; the box of one whose launcher died is removed through its own connection before
# another build takes its place, and while that connection can't, the next build stops and says so. Below 12 GiB on
# Apple Silicon, ask for :app:ci alone (optionally with --max-workers=2). The box builds its heaviest
# prerequisites in fresh Gradle processes with bounded JVM, JIT code-cache and malloc settings before it
# runs :app:ci, all in the same slot; an 8 GiB Mac needs a 4 GiB applehv Rosetta VM with GRADLE_BOX_MEMORY=3
# (Issue #936).
# GRADLE_BOX_KEYSTORE names a debug key to mount instead of ~/.android/debug.keystore. Set it empty to
# leave the host key alone and let the box make its own.
#
# Idle slot homes are evicted oldest first above 40 GiB (GRADLE_BOX_CACHE_BYTES overrides it): a home
# is about 6, and a build in a new one starts cold.
# Running slots and the shared seed stay intact, even if they alone exceed the target.
# A new seed is made only when the cache and its copy fit; its contents are then read-only.
# An older seed or a lowered limit can still leave the cache over target.
# Parse the complete body before running it. Edits to this file cannot change an active build.
main() {
set -euo pipefail

also=()
while [[ ${1:-} == --also=* ]]; do
    dir=${1#--also=}
    if [[ ! -d $dir ]]; then
        echo "gradle-box: --also: no folder at $dir" >&2
        exit 1
    fi
    also+=("$(cd "$dir" && pwd -P)")
    shift
done

here=$(dirname "${BASH_SOURCE[0]}")
containerfile=$here/Containerfile
# The tag is a hash of the Containerfile. A change builds a new image. A match reuses the old one.
image_id=$(python3 -c 'import hashlib, pathlib, sys; print(hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest())' "$containerfile")
image=localhost/crosstune-gradle-box:$image_id
host=$(uname -s)
platform=()
if [[ $host == Darwin && $(sysctl -n hw.optional.arm64 2>/dev/null) == 1 ]]; then
    # Robolectric's Linux native runtime runs on amd64.
    platform=(--platform linux/amd64)
    image+=-amd64
fi
root=$(git -C "$here" rev-parse --show-toplevel)
root=$(cd "$root" && pwd -P)
checkouts=("$root")
unique_also=()
for dir in ${also[@]+"${also[@]}"}; do
    seen=0
    for checkout in "${checkouts[@]}"; do
        [[ $checkout != "$dir" ]] || seen=1
    done
    if ((!seen)); then
        checkouts+=("$dir")
        unique_also+=("$dir")
    fi
done
also=(${unique_also[@]+"${unique_also[@]}"})
common=$(cd "$root" && cd "$(git rev-parse --git-common-dir)" && pwd)
state=${GRADLE_BOX_DIR:-${XDG_CACHE_HOME:-$HOME/.cache}/crosstune-gradle-box}
asked_sdk=${GRADLE_BOX_ANDROID_HOME:-${ANDROID_HOME:-}}
sdk=${asked_sdk:-$HOME/Android/Sdk}
# Where Android Studio puts it on a Mac.
[[ -d $sdk || -n $asked_sdk || ! -d $HOME/Library/Android/sdk ]] || sdk=$HOME/Library/Android/sdk
key=${GRADLE_BOX_KEYSTORE-$HOME/.android/debug.keystore}

if [[ ! -d $sdk ]]; then
    echo "gradle-box: no Android SDK at $sdk. Check GRADLE_BOX_ANDROID_HOME or ANDROID_HOME." >&2
    exit 1
fi
sdk=$(cd "$sdk" && pwd -P)
if [[ $host == Darwin ]]; then
    for tool in "$sdk"/build-tools/*/aapt2 "$sdk"/cmake/*/bin/cmake; do
        [[ -f $tool ]] || continue
        # A Mach-O SDK tool cannot run inside the Linux container.
        case $(LC_ALL=C od -An -N4 -tx1 "$tool" | tr -d '[:space:]') in
            feedface|feedfacf|cefaedfe|cffaedfe|cafebabe|bebafeca|cafebabf|bfbafeca)
                echo "gradle-box: $tool is a macOS binary. Set GRADLE_BOX_ANDROID_HOME to a Linux Android SDK." >&2
                exit 1;;
        esac
    done
fi

# flock(1) isn't on a Mac. The lock is on the open file, so it stays with this shell, which keeps the
# file open, after python3 that took it is gone. "now" gives up when another holds it.
lock() {
    python3 -c 'import fcntl, sys
try:
    fcntl.flock(int(sys.argv[1]), fcntl.LOCK_EX | (fcntl.LOCK_NB if sys.argv[2:] else 0))
except BlockingIOError:
    sys.exit(1)' "$@"
}

meminfo=${GRADLE_BOX_MEMINFO:-/proc/meminfo}

# A valid list without a default prints nothing. A failed lookup must not start an unpinned build.
known_connection() {
    podman system connection list --format json | python3 -c 'import json, sys
try:
    connections = json.load(sys.stdin)
    if not isinstance(connections, list):
        sys.exit(1)
    if sys.argv[1:]:
        value = next(c["URI"] for c in connections if c["Name"] == sys.argv[1])
    else:
        defaults = [c["Name"] for c in connections if c["Default"]]
        if not defaults:
            sys.exit(0)
        value, = defaults
    if not isinstance(value, str) or not value.strip() or value.splitlines() != [value]:
        sys.exit(1)
    print(value)
except (ValueError, TypeError, KeyError, StopIteration):
    sys.exit(1)' "$@"
}

# Two Podman connections can share this queue, its checkouts and its Gradle homes, but not their boxes.
# Asked through another connection to remove a box by name, podman finds none and --ignore calls that done,
# so a waiter freed the slot and checkout of a box still building (Issue #1658). So this launcher keeps the
# connection it started with, even if the default changes meanwhile, and its owner record names it: a
# waiter removes the box through that connection, and frees nothing while that connection can't.
if [[ ! -r $meminfo && -z ${CONTAINER_CONNECTION:-} && -z ${CONTAINER_HOST:-} ]]; then
    if ! default_connection=$(known_connection); then
        echo "gradle-box: cannot read the default Podman connection" >&2
        exit 1
    fi
    if [[ -n $default_connection ]]; then
        export CONTAINER_CONNECTION=$default_connection
    fi
fi
connection_uri=
if [[ -n ${CONTAINER_CONNECTION:-} ]] && ! connection_uri=$(known_connection "$CONTAINER_CONNECTION"); then
    echo "gradle-box: podman has no connection named $CONTAINER_CONNECTION" >&2
    exit 1
fi

# Off Linux, podman runs the box in a machine of its own, which has to be on, and the box can have
# no more memory or CPUs than it has.
machine=
if [[ ! -r $meminfo ]]; then
    if ! machine=$(podman info --format '{{.Host.MemTotal}} {{.Host.CPUs}}' 2>/dev/null) || [[ ! $machine =~ ^[0-9]+\ [0-9]+$ ]]; then
        echo "gradle-box: podman isn't answering. On a Mac, start its machine: podman machine start" >&2
        exit 1
    fi
fi

# Git is in the image. Hold the lock only for the build, so a Gradle slot stays free meanwhile.
ensure_box_image() {
    mkdir -p "$state"
    exec 8>"$state/image.lock"
    lock 8
    if ! nice -n 10 podman image exists "$image"; then
        echo "gradle-box: building $image" >&2
        local start
        start=$(date +%s)
        nice -n 10 podman build "${platform[@]+"${platform[@]}"}" -t "$image" -f "$containerfile" "$(dirname "$containerfile")"
        echo "gradle-box: image built in $(( $(date +%s) - start ))s" >&2
    fi
    exec 8>&-
}
ensure_box_image

# A shared Podman store can see PIDs from different hosts and PID namespaces. Only this queue, user
# and process view can tell whether one of its owners is gone. A hostname does not identify that view.
read -r scope nonce < <(python3 -c 'import hashlib, os, subprocess, sys, uuid
from pathlib import Path
view = ""
if sys.argv[1] == "Linux":
    try:
        # NSpid starts in the namespace that mounted procfs. More than one entry
        # means /proc/<pid> and kill <pid> use different views, even if the numbers match.
        status = Path("/proc/self/status").read_text()
        pids = next((line.split()[1:] for line in status.splitlines() if line.startswith("NSpid:")), [])
        if pids == [str(os.getpid())]:
            boot = Path("/proc/sys/kernel/random/boot_id").read_text().strip()
            namespace = os.readlink("/proc/self/ns/pid")
            view = f"{boot}:{namespace}"
    except OSError:
        pass
else:
    view = subprocess.check_output(["sysctl", "-n", "kern.bootsessionuuid"], text=True).strip()
key = f"{view}:{os.getuid()}:{os.path.realpath(sys.argv[2])}"
print(hashlib.sha256(key.encode()).hexdigest() if view else "unverified", uuid.uuid4().hex)' "$host" "$state")

process_start() {
    local pid=$1 info life
    local -a fields
    if [[ $host == Linux ]]; then
        # Read to EOF, since the parenthesized command name can contain spaces, parentheses and newlines.
        { IFS= read -r -d '' info || [[ -n ${info:-} ]]; } 2>/dev/null < "/proc/$pid/stat" || return 1
        read -r -a fields <<< "${info##*) }"
        # Fields after the command name start at 3. The start time is field 22, in ticks since boot.
        [[ ${fields[19]:-} =~ ^[0-9]+$ ]] || return 1
        life=${fields[0]}
        info=${fields[19]}
    else
        info=$(TZ=UTC0 LC_ALL=C PATH=/usr/bin:/bin ps -o state= -o lstart= -p "$pid" 2>/dev/null) || return 1
        read -r life info <<< "$info"
        info=${info//[[:space:]]/}
        [[ -n $info ]] || return 1
    fi
    # A zombie has closed its lock. It still has a start time and passes kill -0,
    # so report no matching start time until its parent collects it.
    [[ $life != Z* ]] || return 0
    printf '%s\n' "${info//:/_}"
}

owner_gone() {
    local pid=$1 expected=$2 actual
    if actual=$(process_start "$pid"); then
        [[ $actual != "$expected" ]]
    else
        # If the process still exists but we could not read its start time, leave its box alone.
        if kill -0 "$pid" 2>/dev/null; then
            return 1
        fi
        return 0
    fi
}

if [[ $scope == unverified ]]; then
    started_at=unknown
elif ! started_at=$(process_start "$$"); then
    # A waiter needs a real start time to tell a reused PID from a live Mac launcher.
    echo "gradle-box: cannot read the launcher's start time. No build was submitted. Try again." >&2
    return 1
fi
box_prefix=gradle-box-v2-$scope-
box_label=io.github.astrovm.crosstune.gradle-box.scope=$scope
owners=$state/owners/$scope
# Each run gets its own random suffix, even if two clients share a PID and start time. Podman refuses
# a duplicate name instead of replacing a live box. Reapers use the exact name, never just its PID.
box_name=$box_prefix$$-$started_at-$nonce

box_owner_gone() {
    local name=$1
    [[ $name == "$box_prefix"* && ${name#"$box_prefix"} =~ ^([1-9][0-9]*)-([a-zA-Z0-9_]+)-[0-9a-f]{32}$ ]] || return 1
    [[ $# == 1 || ${BASH_REMATCH[1]} == "$2" ]] || return 1
    owner_gone "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}"
}

# A closed terminal can reject the write. A log reader that has exited can even
# kill the writer with SIGPIPE. Neither should stop cleanup or change the exit code.
cleanup_warning() {
    (echo "gradle-box: $1" >&2) || true
}

# Any arguments after the box's name come before podman, to choose the connection it goes through.
remove_orphaned_box() {
    local name=$1
    shift
    if ! "$@" podman rm --force --time 0 --ignore "$name" >/dev/null; then
        cleanup_warning "cannot remove the orphaned box $name"
        return 1
    fi
}

# Removes the box an owner record names through the connection that ran it, as the launcher set it up: the
# same variables, with a named connection still at the URI it had then. A record from an older script names
# no connection, and its box is removed through this one, as that script would have.
remove_recorded_box() {
    local owned=$1 name=$2 line recorded='' connection='' host='' sshkey='' uri='' now
    local -a through=(env -u CONTAINER_CONNECTION -u CONTAINER_HOST -u CONTAINER_SSHKEY)
    # The first line, the box's name, starts with none of these.
    while IFS= read -r line; do
        case $line in
            connection=*) recorded=1; connection=${line#*=};;
            host=*) host=${line#*=};;
            sshkey=*) sshkey=${line#*=};;
            uri=*) uri=${line#*=};;
        esac
    done <<< "$3"
    [[ -n $recorded ]] || { remove_orphaned_box "$name"; return; }
    if [[ -n $connection ]] && { ! now=$(known_connection "$connection") || [[ $now != "$uri" ]]; }; then
        cleanup_warning "the box $name ran through the Podman connection $connection, which is not at $uri any more. Delete $owned once that box is gone (Issue #1658)."
        return 1
    fi
    [[ -z $connection ]] || through+=("CONTAINER_CONNECTION=$connection")
    [[ -z $host ]] || through+=("CONTAINER_HOST=$host")
    [[ -z $sshkey ]] || through+=("CONTAINER_SSHKEY=$sshkey")
    if ! remove_orphaned_box "$name" "${through[@]}"; then
        cleanup_warning "the box ran through Podman at ${connection:-${host:-its default}}. Start that machine, or delete $owned once that box is gone (Issue #1658)."
        return 1
    fi
}

# A SIGKILL skips the exit trap and the box goes on building (Issue #1408). Keep ownership apart
# from the ticket, which an older waiter may delete. Check this small directory on every wait.
reap_owned_boxes() {
    [[ $scope != unverified ]] || return 0
    local owned record entry name pid current
    for owned in "$owners"/*; do
        # Take the name and connection from the same record even if another waiter
        # has already finished removing it by the time we check the owner.
        record=''
        IFS= read -r -d '' record 2>/dev/null < "$owned" || [[ -n $record ]] || continue
        name=${record%%$'\n'*}
        entry=${owned##*/}
        pid=${entry##*.}
        box_owner_gone "$name" "$pid" || continue
        remove_recorded_box "$owned" "$name" "$record" || return 1
        # Another reaper may have finished first. Do not remove a new ticket or start marker that
        # has since taken its place, even if the clock moved back and the PID was reused.
        exec 7>"$state/queue.lock"
        lock 7
        if IFS= read -r current 2>/dev/null < "$owned" && [[ $current == "$name" ]]; then
            rm -f "$state/queue/$entry" "$state/checkouts/$entry" "$owned"
            kill -0 "$pid" 2>/dev/null || rm -f "$state/started/$pid"
        fi
        exec 7>&-
    done
}

list_boxes() {
    # macOS has no timeout(1), and not every Linux timeout kills helpers that keep the pipe open.
    python3 -c 'import contextlib, os, signal, subprocess, sys
listing = subprocess.Popen(sys.argv[1:], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, start_new_session=True)
try:
    names, _ = listing.communicate(timeout=2)
except subprocess.TimeoutExpired:
    with contextlib.suppress(ProcessLookupError):
        os.killpg(listing.pid, signal.SIGKILL)
    sys.exit(1)
if listing.returncode:
    sys.exit(1)
sys.stdout.buffer.write(names)' "$@"
}

warned_late_sweep=
reap_late_boxes() {
    [[ $scope != unverified ]] || return 0
    local names name
    # Podman can create a box after we tried to remove it and cleared its record. The label
    # travels with the box, so the next attempt to take a slot can find it without that record.
    # Only ask Podman when the queue lets this waiter through. Do it even under memory pressure,
    # since the late box may be the reason the machine is under pressure.
    if ! names=$(list_boxes podman ps --all --filter "label=$box_label" --filter "name=^$box_prefix" --format '{{.Names}}' 2>/dev/null); then
        if [[ -z $warned_late_sweep ]]; then
            echo "gradle-box: skipping the late box sweep, Podman listing failed or timed out" >&2
            warned_late_sweep=1
        fi
        return 0
    fi
    while IFS= read -r name; do
        box_owner_gone "$name" || continue
        remove_orphaned_box "$name" || return 1
    done <<< "$names"
}

memory=${GRADLE_BOX_MEMORY:-16}
if [[ ! $memory =~ ^[1-9][0-9]{0,8}$ ]]; then
    echo "gradle-box: GRADLE_BOX_MEMORY must be a positive whole number of GiB (up to 9 digits)" >&2
    exit 1
fi
# Round down only after halving the host RAM. A Podman VM may already be smaller than that.
if [[ -z $machine ]]; then
    available=$(awk '$1 == "MemTotal:" { print int($2 / 2048) }' "$meminfo")
    cores=$(nproc)
else
    host_bytes=$(sysctl -n hw.memsize)
    available=$((host_bytes / 2097152))
    there=$((${machine% *} / 1048576))
    cores=${machine#* }
    ((available <= there)) || available=$there
fi
if [[ ! $available =~ ^[1-9][0-9]*$ ]]; then
    echo "gradle-box: cannot determine a positive memory budget in MiB" >&2
    exit 1
fi
# Tickets use whole GiB across checkouts. A capped build takes the entire queue, even below 1 GiB.
budget=$((available / 1024))
((budget >= 1)) || budget=1
# No more builds than fit at 1 GiB each, however small they ask.
slots=${GRADLE_BOX_SLOTS:-$budget}
((slots <= budget)) || slots=$budget
((slots >= 1)) || slots=1
limit=${memory}g
if ((memory * 1024 > available)); then
    echo "gradle-box: limiting the build to $available MiB (requested $memory GiB)" >&2
    limit=${available}m
    memory=$budget
    # A waiter may have a larger VM or an older budget. The ticket alone rounds down fractional GiB.
    slots=1
fi
cpus=$((cores * memory / budget))
# With the builds at once held to fewer than fit, each has the room of those that don't run.
((cpus >= cores / slots)) || cpus=$((cores / slots))
((cpus >= 1)) || cpus=1
# A fraction, like 0.5, is fine: podman takes it as a share of one CPU.
if [[ -n ${GRADLE_BOX_CPUS:-} ]] && awk -v want="$GRADLE_BOX_CPUS" -v have="$cpus" 'BEGIN { exit !(want > 0 && want < have) }'; then
    cpus=$GRADLE_BOX_CPUS
fi

# A ticket's name sorts by when it asked and ends in who asked, so one left by a killed build can go.
# Keep the memory ticket readable by older checkouts. Store checkout paths beside it.
mkdir -p "$state/queue" "$state/checkouts" "$state/started" "$owners"
# Name and publish in one turn. A later build must not overtake an unpublished earlier ticket.
exec 7>"$state/queue.lock"
lock 7
stamp=$(date +%s%N)
# A clock step or an equal timestamp must not put a new build before one already published.
for queued in "$state"/queue/* "$owners"/*; do
    [[ -f $queued ]] || continue
    order=${queued##*/}
    order=${order%.*}
    [[ $order =~ ^[0-9]+$ ]] || continue
    if ((10#$order >= 10#$stamp)); then stamp=$((10#$order + 1)); fi
done
ticket=$state/queue/$stamp.$$
checkout_ticket=$state/checkouts/${ticket##*/}
started_ticket=$state/started/${ticket##*.}
owner_ticket=$owners/${ticket##*/}
rm -f "$started_ticket"
for recorded in "$state"/checkouts/*; do
    [[ -f $recorded ]] || continue
    kill -0 "${recorded##*.}" 2>/dev/null || rm -f "$recorded"
done
printf '%s\n' "${checkouts[@]}" > "$state/checkouts.$$"
mv "$state/checkouts.$$" "$checkout_ticket"
echo "$memory" > "$state/ticket.$$"
if [[ $scope != unverified ]]; then
    printf '%s\n' "$box_name" "connection=${CONTAINER_CONNECTION:-}" "host=${CONTAINER_HOST:-}" \
        "sshkey=${CONTAINER_SSHKEY:-}" "uri=$connection_uri" > "$state/owner.$$"
    mv "$state/owner.$$" "$owner_ticket"
fi
mv "$state/ticket.$$" "$ticket"
exec 7>&-
sdk_properties=
trap 'rm -f "$ticket" "$checkout_ticket" "$started_ticket" "$owner_ticket" "$state/started.$$.tmp"; if [[ -n $sdk_properties ]]; then rm -f "$sdk_properties"; fi' EXIT

# How many asked before this build and aren't done, and the memory they asked for, added up. A ticket
# with nothing in it is from a checkout whose script doesn't write it: that one asked for 16 or less.
ahead_of_me() {
    local other asked checkout line recorded started limit owned entry count=0 sum=0 overlap=0 waiting=0 cap=$slots
    for other in "$state"/queue/*; do
        [[ $other == "$ticket" || $other > "$ticket" ]] && continue
        # If a newer owner dies after the sweep, keep its place until the next sweep removes its box.
        if [[ -f $owners/${other##*/} ]] || kill -0 "${other##*.}" 2>/dev/null; then
            asked=$(head -n 1 "$other" 2>/dev/null) || continue
            [[ $asked =~ ^[0-9]+$ ]] || asked=16
            count=$((count + 1))
            sum=$((sum + asked))
            started=$state/started/${other##*.}
            if [[ -f $started ]]; then
                limit=$(head -n 1 "$started" 2>/dev/null) || limit=1
                [[ $limit =~ ^[0-9]+$ ]] || limit=1
                ((limit >= 1)) || limit=1
                ((limit < cap)) && cap=$limit
            else
                # Older scripts do not publish a start marker: let them finish before passing them.
                waiting=1
            fi
            recorded=$state/checkouts/${other##*/}
            # Also read the intermediate multi-line tickets while those builds finish.
            [[ -f $recorded ]] || recorded=$other
            while IFS= read -r line; do
                for checkout in "${checkouts[@]}"; do
                    [[ $line != "$checkout" ]] || overlap=1
                done
            done < <(cat "$recorded" 2>/dev/null)
        else
            rm -f "$other" "$state/checkouts/${other##*/}" "$state/started/${other##*.}"
        fi
    done
    # An older waiter may have dropped a ticket since the sweep. A box the line can no longer
    # count must finish or be reaped before this build starts.
    for owned in "$owners"/*; do
        entry=${owned##*/}
        if [[ -f $owned && $entry < ${ticket##*/} && ! -f $state/queue/$entry ]]; then
            waiting=1
        fi
    done
    echo "$count $sum $overlap $waiting $cap"
}

pressure=${GRADLE_BOX_PRESSURE:-/proc/pressure/memory}
stall_limit=${GRADLE_BOX_STALL_LIMIT:-10}

# One number from the line where every task waited on memory: avg10, a share of the last 10 s in
# whole percent, or total, the microseconds since the machine started. 0 where Linux doesn't tell.
stalled() {
    [[ -r $pressure ]] || { echo 0; return; }
    # The total is printed as Linux writes it, since some awks print no number past 2^31 with %d.
    awk -v key="$1=" '$1 == "full" { for (i = 2; i <= NF; i++) if (index($i, key) == 1) { value = substr($i, length(key) + 1); print (key == "avg10=" ? int(value) : value); found = 1 } }
        END { if (!found) print 0 }' "$pressure"
}

take_a_slot() {
    local n
    for ((n = 1; n <= slots; n++)); do
        exec 9>"$state/slot-$n.lock"
        if lock 9 now; then
            slot=$n
            return 0
        fi
    done
    exec 9>&-
    return 1
}

said=
while :; do
    reap_owned_boxes
    read -r ahead asked_ahead overlap waiting cap < <(ahead_of_me)
    lately=$(stalled avg10)
    # The first in line always fits, as nothing is ahead of it.
    fits=$((!overlap && !waiting && ahead < cap && (ahead == 0 || asked_ahead + memory <= budget)))
    if ((fits)); then
        reap_late_boxes
        if ((lately <= stall_limit)) && take_a_slot; then
            break
        fi
    fi
    if ((overlap)); then
        why="a checkout is already in use, $ahead ahead of you"
    elif ((!fits)); then
        why="$ahead ahead of you"
    else
        why="the machine is out of memory, stalled $lately% of the last 10 s"
    fi
    # Said once for each change in who's ahead, and once for running out of memory.
    if [[ ${why%%,*} != "${said%%,*}" ]]; then
        echo "gradle-box: waiting, $why" >&2
    fi
    said=$why
    sleep 1
done

# The previous owner can die while we list boxes. Check again with the slot locked
# before touching the Gradle home it may have been using.
reap_owned_boxes

echo "$slots" > "$state/started.$$.tmp"
mv "$state/started.$$.tmp" "$started_ticket"

python3 "$(dirname "${BASH_SOURCE[0]}")/clean-cache.py" "$state" "$slot"
home=$state/gradle-$slot
seed=$state/seed
mkdir -p "$home"
# Gradle itself isn't a dependency, so the read-only cache doesn't cover it.
# A copy that shares the files' blocks where the disk can, and copies them where it can't. Which cp
# is here is asked first, as a second try after one that failed halfway would copy into what it left.
copy() {
    if cp --version >/dev/null 2>&1; then
        cp -a --reflink=auto "$1" "$2"
    else
        cp -a -c "$1" "$2"
    fi
}
# What a folder takes on disk, in bytes.
bytes() {
    echo $(($(du -sk "$1" | cut -f1) * 1024))
}
if [[ -d $seed/wrapper && ! -d $home/wrapper ]]; then
    copy "$seed/wrapper" "$home/wrapper"
fi
box=(--rm --name "$box_name" "${platform[@]+"${platform[@]}"}" --cpus "$cpus" --memory "$limit" --memory-swap "$limit"
    -v "$root:$root" -v "$sdk:$sdk:ro" -v "$home:$home"
    -w "$root" -e "ANDROID_HOME=$sdk" -e "GRADLE_USER_HOME=$home")
if [[ $scope != unverified ]]; then
    box+=(--label "$box_label")
fi
# So the box can tell how the machine runs amd64 (in-box.sh). Under Rosetta each Java process's threads also take
# malloc arenas of their own, which Gradle on an M1 filled with 1.4 GiB. With two arenas alone, glibc still grew
# its dynamic mmap threshold up to 32 MiB and kept ~889 MiB in the main brk heap of a -Xmx768m Gradle daemon.
# Pinning mmap and trim thresholds to 128 KiB cut that daemon from 1968 MiB to 576 MiB, cut testDebugUnitTest
# anonymous memory from 3018 MiB (OOM) to 2306 MiB, and let compile, lint and R8 fit in a 3 GiB container
# (Issue #936). Measured under Rosetta only: through qemu the box gets them too, unmeasured.
((${#platform[@]} == 0)) || box+=(-e GRADLE_BOX_AMD64_ON_ARM=1 -e MALLOC_ARENA_MAX=2 -e MALLOC_MMAP_THRESHOLD_=131072 -e MALLOC_TRIM_THRESHOLD_=131072)
if [[ -n ${GRADLE_BOX_MEMORY_HIGH:-} ]]; then
    box+=(--cgroup-conf "memory.high=$(awk -v gib="$GRADLE_BOX_MEMORY_HIGH" 'BEGIN { printf "%d", gib * 1073741824 }')")
fi
# The replay's inputs can be kept apart from any checkout, for all of them (syncreplay.py).
if [[ -n ${SYNCREPLAY_DIR:-} ]]; then
    box+=(-v "$SYNCREPLAY_DIR:$SYNCREPLAY_DIR" -e "SYNCREPLAY_DIR=$SYNCREPLAY_DIR")
fi
if [[ ${SYNCREPLAY_ACTIVE:-} == 1 ]]; then
    box+=(-e SYNCREPLAY_ACTIVE=1)
fi
# So are SongCheck's, as songs' words are people's and stay out of every checkout (scripts/readingsaudit).
if [[ -n ${SONGCHECK_DIR:-} ]]; then
    box+=(-v "$SONGCHECK_DIR:$SONGCHECK_DIR")
fi
# So are the matcher's, as they're what the services answered (scripts/matchcheck/replay.py).
if [[ -n ${MATCHCHECK_DIR:-} ]]; then
    box+=(-v "$MATCHCHECK_DIR:$MATCHCHECK_DIR" -e "MATCHCHECK_DIR=$MATCHCHECK_DIR" -e "MATCHCHECK_LABEL=${MATCHCHECK_LABEL:-head}" -e "MATCHCHECK_APPLE_DOWN=${MATCHCHECK_APPLE_DOWN:-0}" -e "MATCHCHECK_BOTH=${MATCHCHECK_BOTH:-0}" -e "MATCHCHECK_REQUIRE_PROOFS=${MATCHCHECK_REQUIRE_PROOFS:-0}" -e "MATCHCHECK_PROBE=${MATCHCHECK_PROBE:-0}")
fi
# A worktree keeps its Git data in the main checkout, which may be somewhere else.
[[ $common == "$root"/* ]] || box+=(-v "$common:$common:ro")
for dir in ${also[@]+"${also[@]}"}; do
    box+=(-v "$dir:$dir")
done
# AGP reads local.properties before the environment. The checkout may name an SDK, NDK or CMake
# from the host. The box uses its own SDK settings, including for each extra checkout.
if [[ $host == Darwin || -n ${GRADLE_BOX_ANDROID_HOME:-} ]]; then
    for dir in "${checkouts[@]}"; do
        [[ -f $dir/local.properties ]] || continue
        [[ -n $sdk_properties ]] || sdk_properties=$(mktemp "$state/local-properties.XXXXXXXX")
        box+=(-v "$sdk_properties:$dir/local.properties:ro")
    done
fi
# The same key as builds outside the box, so its APKs install over theirs.
[[ -n $key && -f $key ]] && box+=(-v "$key:/root/.android/debug.keystore:ro")

if [[ -d $seed/modules-2 ]]; then
    touch "$seed"
    box+=(-v "$seed:$seed:ro" -e "GRADLE_RO_DEP_CACHE=$seed")
fi

# Made apart and moved in whole, so no build reads half of it. A build holds this slot until it's done.
keep_downloads() {
    [[ -d $home/caches/modules-2 && ! -e $seed ]] || return 0
    local limit=${GRADLE_BOX_CACHE_BYTES:-42949672960} used downloads
    used=$(bytes "$state")
    downloads=$(bytes "$home/caches/modules-2")
    [[ ! -d $home/wrapper ]] || downloads=$((downloads + $(bytes "$home/wrapper")))
    ((used + downloads <= limit)) || return 0
    local new=$state/seed.$$
    mkdir -p "$new"
    copy "$home/caches/modules-2" "$new/"
    [[ ! -d $home/wrapper ]] || copy "$home/wrapper" "$new/"
    # Gradle takes a directory with these in it for one in use, not a read-only copy.
    find "$new" \( -name '*.lock' -o -name gc.properties \) -delete
    # A rename, which fails when another build's seed is there already, where mv would move into it.
    python3 -c 'import os, sys; os.rename(sys.argv[1], sys.argv[2])' "$new" "$seed" 2>/dev/null || rm -rf "$new"
}

stalled_before=$(stalled total)
# Split only a single :app:ci with options safe to repeat. Leave other tasks, task options,
# exclusions and commands such as --dry-run and --continue to a single Gradle invocation.
small_mac_ci() {
    ((${#platform[@]} && memory < 12)) || return 1
    local ci=0
    while (($#)); do
        case "$1" in
            :app:ci) ci=$((ci + 1));;
            --max-workers) shift; [[ ${1:-} =~ ^[1-9][0-9]*$ ]] || return 1;;
            --max-workers=*) [[ ${1#*=} =~ ^[1-9][0-9]*$ ]] || return 1;;
            --stacktrace|--info|--offline|--no-daemon|--build-cache|--no-build-cache|--console=plain) ;;
            *) return 1;;
        esac
        shift
    done
    ((ci == 1))
}
split=0
if small_mac_ci "$@"; then
    split=1
    box+=(-e GRADLE_BOX_SPLIT_CI=1 -e "GRADLE_BOX_TEST_INIT=$root/scripts/gradle-box/small-mac-tests.init.gradle")
fi
# A child rather than exec, so the ticket goes when it ends, and stopping this stops the build.
if ((split || ${#also[@]})); then
    # Each checkout in turn, all of them whatever fails: the first failure is the exit code.
    run=(bash "$root/scripts/gradle-box/each-checkout.sh" "${#also[@]}" "${also[@]+"${also[@]}"}" "$@")
else
    run=(./gradlew --no-daemon "$@")
fi
# The box's own memory, which the machine's pressure above doesn't show, is told from inside it.
run=("$root/scripts/gradle-box/in-box.sh" "${run[@]}")
child=
stopped=
trap 'stopped=1; [[ -z $child ]] || kill -TERM "$child" 2>/dev/null || true' HUP INT TERM
launch=(nice -n 10)
if [[ $host == Linux ]]; then
    # The Podman client must not create a box after a killed shell's owner record is reaped.
    # Check the parent after arming PR_SET_PDEATHSIG, in case it already died before prctl.
    # Exec keeps the same PID, so the shell still forwards a stop directly to Podman.
    # If prctl is refused, the box still waits for the launcher below. BASHPID names
    # the parent even inside a subshell, where $$ can name another shell.
    launch+=(python3 -c 'import ctypes, os, signal, sys
PR_SET_PDEATHSIG = 1
libc = ctypes.CDLL(None, use_errno=True)
if libc.prctl(PR_SET_PDEATHSIG, ctypes.c_ulong(signal.SIGKILL), 0, 0, 0) != 0:
    print(f"gradle-box: Podman runs without a parent-death signal: {os.strerror(ctypes.get_errno())}", file=sys.stderr)
if os.getppid() != int(sys.argv[1]):
    sys.exit(128 + signal.SIGKILL)
os.execvp(sys.argv[2], sys.argv[2:])' "$BASHPID")
fi
# A remote Podman can accept a request after the launcher dies, even after an older
# checkout has reused the slot (Issue #1442). The box asks this launcher to let it run.
# Send the check with the request so switching checkouts cannot change it. The Gradle
# home is already shared with the box. Each request has its own random name there.
# A forced stop can leave one of these files behind. Only this launcher owns the slot now.
rm -f "$home"/.gradle-box-*.request "$home"/.gradle-box-*.request.go
request=$home/.gradle-box-$nonce.request
guard=$(cat <<'BASH'
# As PID 1 the shell needs a handler to honor a stop before it hands over to in-box.sh.
trap 'exit 143' HUP INT TERM
request=$1
shift
: > "$request" || exit 125
for ((n=0; n<100; n++)); do
    if [[ -f $request.go ]]; then
        rm -f "$request.go"
        # Keep the stop handler until in-box.sh installs its own. An exec
        # would reset it, and PID 1 ignores an unhandled TERM.
        source "$@"
        exit
    fi
    sleep 0.05
done
rm -f "$request"
echo "gradle-box: no answer from the launcher. No build was started." >&2
exit 125
BASH
)
"${launch[@]}" podman run "${box[@]}" "$image" bash -c "$guard" gradle-box "$request" "${run[@]}" &
child=$!
[[ -z $stopped ]] || kill -TERM "$child" 2>/dev/null || true
while [[ -z $stopped ]] && kill -0 "$child" 2>/dev/null; do
    if [[ -f $request ]]; then
        # A timed-out box may already have removed its request.
        mv "$request" "$request.go" 2>/dev/null || true
        break
    fi
    # A signal to the process group interrupts sleep too. Still wait for the
    # client and clean up its container before giving up the slot.
    sleep 0.05 || break
done
# A stop ends the wait early, with 128 and the signal: while the build still runs, wait again for its own code.
while :; do
    status=0
    wait "$child" || status=$?
    if ((status <= 128)) || ! kill -0 "$child" 2>/dev/null; then
        break
    fi
done
# A later user of this slot retries removal before submitting its request.
rm -f "$request" "$request.go" || cleanup_warning "could not remove the request files in $home"
if ((status == 0)) && [[ -z $stopped ]]; then
    keep_downloads
else
    # A failed client can leave a box running. If removal fails, keep the owner
    # for another waiter to retry and report the original exit code.
    remove_orphaned_box "$box_name" || owner_ticket=
fi
lost=$((($(stalled total) - stalled_before) / 1000000))
if ((lost >= 5)); then
    cleanup_warning "the machine was out of memory for $lost s of this build. A test that timed out may have waited on that, not on the app (Issue #852)."
fi
touch "$home"
return "$status"

}

main "$@"; exit
