#!/usr/bin/env bash
# open.sh APP PICTURE: opens the app on this screen as a person does, checks its window, and saves a picture of it. Then opens it
# again where it can't have one.
# It needs openbox, xdotool, xprop, xwininfo and ImageMagick's import.
set -euo pipefail
app=$1 picture=$2
fail() { echo "open.sh: $1" >&2; exit 1; }
# Its files go in a folder of this run's own.
XDG_DATA_HOME=$(mktemp -d)
export XDG_DATA_HOME

# The screen may still be starting, and a window is only put away by whoever manages them.
soon() { for _ in $(seq 60); do "$@" > /dev/null 2>&1 && return; sleep 0.5; done; return 1; }
managed() { xprop -root _NET_SUPPORTING_WM_CHECK | grep -q 'window id'; }
soon xprop -root || fail "there's no screen"
openbox & manager=$!
trap 'kill "$manager" 2>/dev/null || true' EXIT
soon managed || fail "nobody manages the windows"

"$app" & opened=$!
trap 'kill "$opened" "$manager" 2>/dev/null || true' EXIT
window() { xdotool search --onlyvisible --class '^cc\.crosstune\.Crosstune$'; }
seen() { soon window || fail "$1"; }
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

# With no graphics driver there's no window: it says so and ends, rather than stay behind unseen.
ended=0
said=$(VK_DRIVER_FILES=/none VK_ICD_FILENAMES=/none __EGL_VENDOR_LIBRARY_FILENAMES=/none timeout 60 "$app" 2>&1) || ended=$?
if [ "$ended" != 1 ] || ! grep -q "the window can't be opened" <<< "$said"; then
  fail "with no graphics driver it ended with $ended: $said"
fi
