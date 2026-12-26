#!/usr/bin/env bash
# open.sh APP PICTURE: opens the app on this screen as a person does, checks its window, and saves a picture of it.
# It needs a window manager, xdotool, xprop, xwininfo and ImageMagick's import.
set -euo pipefail
app=$1 picture=$2
fail() { echo "open.sh: $1" >&2; exit 1; }
# Its files go in a folder of this run's own.
XDG_DATA_HOME=$(mktemp -d)
export XDG_DATA_HOME

"$app" & opened=$!
trap 'kill "$opened" 2>/dev/null || true' EXIT
window() { xdotool search --onlyvisible --class '^cc\.crosstune\.Crosstune$'; }
seen() { for _ in $(seq 30); do window > /dev/null && return; sleep 1; done; fail "$1"; }
seen "no window came up"
id=$(window)
[ "$(wc -l <<< "$id")" = 1 ] || fail "more than one window: $id"
[ "$(xdotool getwindowname "$id")" = Crosstune ] || fail "the window isn't named Crosstune"
xwininfo -id "$id" | grep -q -- '-geometry 440x760' || fail "the window isn't 440 by 760: $(xwininfo -id "$id" | grep geometry)"
xprop -id "$id" WM_NORMAL_HINTS | grep -q 'minimum size: 340 by 420' || fail "the window can get too small"
# What it says there needs a moment.
sleep 10
import -window root "$picture"
[ -n "$(ls "$XDG_DATA_HOME/crosstune")" ] || fail "its files aren't in $XDG_DATA_HOME/crosstune"

# A second one hands over to the first, which comes back to the front.
xdotool windowminimize "$id"
for _ in $(seq 10); do window > /dev/null || break; sleep 1; done
! window > /dev/null || fail "the window didn't go away"
timeout 20 "$app" || fail "a second one didn't hand over: $?"
seen "the first one didn't come back"

xdotool windowactivate --sync "$id" key --clearmodifiers alt+F4
for _ in $(seq 20); do kill -0 "$opened" 2>/dev/null || break; sleep 1; done
! kill -0 "$opened" 2>/dev/null || fail "it stays open with its window closed"
wait "$opened" || fail "it ended with $?"
