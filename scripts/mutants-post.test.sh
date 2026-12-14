#!/usr/bin/env bash
# Tests scripts/mutants-post.sh against a fake gh that records what would be posted.
set -euo pipefail
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/bin"
cat > "$work/bin/gh" <<'FAKE'
#!/usr/bin/env bash
case "$1 $2" in
  # Closed issues come newest first only when asked: GitHub's search orders by best match.
  "issue list")
    echo "$*" >> "$FAKE/lookups"
    state=open
    if [[ " $* " == *" --state closed "* ]]; then
      state=closed
      [ ! -f "$FAKE/lookup-error" ] || exit 3
      [[ "$*" == *"sort:created-desc"* ]] || exit 0
    fi
    if [ -f "$FAKE/$state" ]; then cat "$FAKE/$state"; fi
    ;;
  "issue create") echo "$4" > "$FAKE/title"; while [ $# -gt 0 ]; do [ "$1" = --body-file ] && cp "$2" "$FAKE/post-$(ls "$FAKE" | grep -c post-)"; shift; done; echo "https://github.com/o/r/issues/77"; touch "$FAKE/created" ;;
  "issue comment") n=$3; while [ $# -gt 0 ]; do [ "$1" = --body-file ] && cp "$2" "$FAKE/post-$(ls "$FAKE" | grep -c post-)"; shift; done; echo "$n" >> "$FAKE/commented" ;;
  *) echo "unexpected: $*" >&2; exit 1 ;;
esac
FAKE
chmod +x "$work/bin/gh"
export PATH="$work/bin:$PATH"
fail() { echo "FAIL: $1" >&2; exit 1; }
run_case() { export FAKE="$work/$1"; mkdir -p "$FAKE"; }

# A long report with no open issue opens one, then comments; every row survives, and each piece fits.
run_case long
{ echo "Parts 1: run"; echo; echo '### Lived (5000)'; echo '```'; for i in $(seq 1 5000); do echo "src/a.ts:$i  survived: StringLiteral → \"x\""; done; echo '```'; } > "$work/report.md"
"$here/mutants-post.sh" "$work/report.md" true > /dev/null
[ -f "$FAKE/created" ] || fail "no issue created"
[ "$(cat "$FAKE"/post-* | grep -c '^src/a.ts:')" = 5000 ] || fail "rows lost"
pieces=$(find "$FAKE" -name 'post-*' | wc -l)
[ "$pieces" -gt 1 ] || fail "not split"
grep -q 77 "$FAKE/commented" || fail "comments not on the new issue"
for f in "$FAKE"/post-*; do
  [ "$(wc -c < "$f")" -le 60000 ] || fail "piece over the limit"
  [ $(( $(grep -c '^```' "$f") % 2 )) = 0 ] || fail "unbalanced fence"
done
grep -q "Continued, 2 of $pieces" "$FAKE/post-1" || fail "no continuation line"

# A short report on an open issue is one comment.
run_case short; echo 12 > "$FAKE/open"
printf "Parts 1\n\n### Lived (1)\n\`\`\`\nsrc/a.ts:1 x\n\`\`\`\n" > "$work/report.md"
"$here/mutants-post.sh" "$work/report.md" true > /dev/null
[ "$(cat "$FAKE/commented")" = 12 ] || fail "not one comment on 12"
[ ! -f "$FAKE/created" ] || fail "opened a second issue"

# A new issue says which closed issue has the newest report of each part it has none for yet, and the whole report
# follows as comments.
run_case reopened; echo 1010 > "$FAKE/closed"
printf "Parts 48\n\n### Lived (1)\n\`\`\`\nsrc/a.ts:1 x\n\`\`\`\n" > "$work/report.md"
"$here/mutants-post.sh" "$work/report.md" true > /dev/null
[ -f "$FAKE/created" ] || fail "no issue created"
grep -Fxq 'issue list --state closed --search in:title "Missed mutants" sort:created-desc --json number --jq .[0].number // empty' "$FAKE/lookups" || fail "did not look up the latest closed report"
[ "$(cat "$FAKE/title")" = 'Missed mutants' ] || fail "the new issue has the wrong title"
[ "$(cat "$FAKE/post-0")" = "Each weekly run reports a quarter of the parts. A part with no report here yet has its newest one in #1010." ] || fail "the new issue does not name the closed one"
cmp -s "$FAKE/post-1" "$work/report.md" || fail "the report is not its first comment"
[ "$(cat "$FAKE/commented")" = 77 ] || fail "not one comment on the new issue"

# Without a previous issue, the first piece goes in the body exactly once.
run_case first
"$here/mutants-post.sh" "$work/report.md" true > /dev/null
[ "$(cat "$FAKE/title")" = 'Missed mutants' ] || fail "wrong first issue title"
cmp -s "$FAKE/post-0" "$work/report.md" || fail "missing first report"
[ ! -f "$FAKE/commented" ] || fail "posted the body again"

# A lookup error is not the same as finding no closed issue.
run_case lookup; touch "$FAKE/lookup-error"
if "$here/mutants-post.sh" "$work/report.md" true > /dev/null; then fail "closed issue lookup failed silently"; fi
[ ! -f "$FAKE/created" ] || fail "opened an issue after a failed lookup"

# A clean report with no open issue opens nothing.
run_case clean
printf 'Parts 1: every change was caught.\n' > "$work/report.md"
"$here/mutants-post.sh" "$work/report.md" false > /dev/null
[ ! -f "$FAKE/created" ] || fail "opened an issue for a clean report"

# A clean rerun still updates an open issue. No need to look for a closed one.
run_case rerun; echo 42 > "$FAKE/open"
"$here/mutants-post.sh" "$work/report.md" false > /dev/null
[ "$(cat "$FAKE/commented")" = 42 ] || fail "the clean rerun did not update the open issue"
cmp -s "$FAKE/post-0" "$work/report.md" || fail "missing clean report"
[ "$(wc -l < "$FAKE/lookups")" = 1 ] || fail "looked up a closed issue on a rerun"

# A row of multi-byte text counts in bytes, not characters.
run_case bytes
{ echo '```'; for i in $(seq 1 3000); do printf 'ñññññññññññññññññññññññññññññññññññññññ%d\n' "$i"; done; echo '```'; } > "$work/report.md"
"$here/mutants-post.sh" "$work/report.md" true > /dev/null
for f in "$FAKE"/post-*; do [ "$(wc -c < "$f")" -le 60000 ] || fail "bytes over the limit"; done
echo "mutants-post: all passed"
