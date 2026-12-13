#!/usr/bin/env bash
# Publish a change's proof evidence to the never-merged `proof` branch, so the PR can embed it.
# Usage: publish-proof.sh <change> <evidence-dir> [remote=origin]
#
# - Copies *.png *.md *.json *.txt *.html (max 5 MiB each) from <evidence-dir> to <change>/ on the
#   `proof` branch, replacing that folder. Other changes' folders are kept.
# - Uses git plumbing (temporary index): no checkout, no local branch, working tree untouched.
# - Prints the pinned base URL, then <evidence-dir>/proof.md with relative links rewritten to it,
#   ready to paste into the PR's "Main scenarios: proven" section.
# The repo is public: everything published here is public.
set -euo pipefail
change="${1:?usage: publish-proof.sh <change> <evidence-dir> [remote]}"
dir="${2:?usage: publish-proof.sh <change> <evidence-dir> [remote]}"
remote="${3:-origin}"
branch=proof
[[ "$change" =~ ^[a-z0-9][a-z0-9._-]*$ ]] || { echo "bad change name: $change" >&2; exit 1; }
[[ -d "$dir" ]] || { echo "no such dir: $dir" >&2; exit 1; }

export GIT_INDEX_FILE; GIT_INDEX_FILE="$(mktemp)"; rm -f "$GIT_INDEX_FILE"
trap 'rm -f "$GIT_INDEX_FILE"' EXIT

parent=""
if git ls-remote --exit-code "$remote" "refs/heads/$branch" >/dev/null 2>&1; then
  git fetch -q "$remote" "refs/heads/$branch"
  parent="$(git rev-parse FETCH_HEAD)"
  git read-tree "$parent"
  git rm -q -r --cached --ignore-unmatch -- "$change" >/dev/null
else
  git read-tree --empty
fi

n=0
shopt -s nullglob
for f in "$dir"/*.png "$dir"/*.md "$dir"/*.json "$dir"/*.txt "$dir"/*.html; do
  size=$(stat -c %s "$f")
  (( size <= 5 * 1024 * 1024 )) || { echo "skip (over 5 MiB): $f" >&2; continue; }
  blob="$(git hash-object -w -- "$f")"
  git update-index --add --cacheinfo "100644,$blob,$change/$(basename "$f")"
  n=$((n + 1))
done
(( n > 0 )) || { echo "no evidence files in $dir" >&2; exit 1; }

tree="$(git write-tree)"
src="$(git rev-parse --short HEAD 2>/dev/null || echo unknown)"
commit="$(git commit-tree "$tree" ${parent:+-p "$parent"} -m "proof: $change @ $src ($n files)")"
git push -q "$remote" "$commit:refs/heads/$branch"

url="$(git remote get-url "$remote" 2>/dev/null || echo "$remote")"
if [[ "$url" =~ github\.com[:/]([^/]+)/([^/.]+)(\.git)?$ ]]; then
  base="https://raw.githubusercontent.com/${BASH_REMATCH[1]}/${BASH_REMATCH[2]}/$commit/$change"
else
  base="$url@$commit/$change"
fi
echo "BASE_URL=$base"
echo "FILES=$n"
if [[ -f "$dir/proof.md" ]]; then
  echo "---- proof.md (links pinned) ----"
  sed -E "s#\]\((\./)?([A-Za-z0-9._-]+\.(png|md|json|txt|html))\)#](${base//#/\\#}/\2)#g" "$dir/proof.md"
fi
