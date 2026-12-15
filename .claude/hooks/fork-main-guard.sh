#!/usr/bin/env bash
# Fork rule: main is the integration branch. Every finished feature is merged into main, and releases are cut
# from main only (the in-app updater compares versionCode = commit count + offset, so a release off a side branch
# can ship an older or duplicate number and leaves features stranded).
#
#   session-start  banner listing every branch with commits not on origin/main
#   stop           warning when the session's current branch has work not on origin/main
#   pre-bash       BLOCKS `gh release create` unless the released commit is on origin/main
#
# Reads the hook's JSON from stdin. Never fails the session: any internal error exits 0.

mode="$1"
input="$(cat)"
field() { printf '%s' "$input" | python3 -c "import json,sys; d=json.load(sys.stdin); print(eval('d'+sys.argv[1]) or '')" "$1" 2>/dev/null; }

cwd="$(field "['cwd']")"
[ -n "$cwd" ] || cwd="$CLAUDE_PROJECT_DIR"
git -C "$cwd" rev-parse --git-dir >/dev/null 2>&1 || exit 0
git -C "$cwd" rev-parse -q --verify origin/main >/dev/null || exit 0

json_message() { python3 -c "import json,sys; print(json.dumps({'systemMessage': sys.argv[1]}))" "$1"; }

unmerged_branches() {
  git -C "$cwd" for-each-ref --format='%(refname:short)' refs/heads refs/remotes/origin |
    grep -v -e '^main$' -e '^origin/main$' -e '^origin/HEAD$' -e '^origin$' |
    while read -r b; do
      n=$(git -C "$cwd" rev-list --count "origin/main..$b" 2>/dev/null || echo 0)
      [ "$n" -gt 0 ] && echo "  - $b: $n commit(s) not on main"
    done
}

case "$mode" in
  session-start)
    list="$(unmerged_branches | sort -u)"
    [ -z "$list" ] && exit 0
    msg="⚠️ FORK RULE: branches with work NOT merged into main:
$list
Finished features MUST be merged into main (then pushed) before release. Unfinished work: say so explicitly."
    python3 -c "import json,sys; print(json.dumps({'systemMessage': sys.argv[1], 'hookSpecificOutput': {'hookEventName': 'SessionStart', 'additionalContext': sys.argv[1]}}))" "$msg"
    ;;
  stop)
    branch="$(git -C "$cwd" branch --show-current 2>/dev/null)"
    [ -z "$branch" ] || [ "$branch" = "main" ] && exit 0
    n=$(git -C "$cwd" rev-list --count "origin/main..HEAD" 2>/dev/null || echo 0)
    [ "$n" -gt 0 ] || exit 0
    json_message "⚠️ MERGE TO MAIN: branch '$branch' has $n commit(s) not on origin/main. When the feature is done: merge into main, push main, release from main."
    ;;
  pre-bash)
    cmd="$(field "['tool_input']['command']")"
    printf '%s' "$cmd" | grep -Eq 'gh[[:space:]]+release[[:space:]]+create' || exit 0
    target="$(printf '%s' "$cmd" | sed -nE 's/.*--target[ =]+"?\$?\(?([^ ")]+).*/\1/p' | head -1)"
    case "$target" in
      ''|git) sha="$(git -C "$cwd" rev-parse HEAD)" ;;  # no --target, or --target $(git rev-parse ...): use HEAD
      *) sha="$(git -C "$cwd" rev-parse -q --verify "$target^{commit}" 2>/dev/null || git -C "$cwd" rev-parse HEAD)" ;;
    esac
    git -C "$cwd" fetch -q origin main 2>/dev/null
    if ! git -C "$cwd" merge-base --is-ancestor "$sha" origin/main 2>/dev/null; then
      echo "BLOCKED (fork rule): release target ${sha:0:10} is not on origin/main. Merge the feature into main and push main first, then release from main." >&2
      exit 2
    fi
    ;;
esac
exit 0
