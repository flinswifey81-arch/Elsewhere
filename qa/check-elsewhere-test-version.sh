#!/usr/bin/env bash
# Print the version only when this fast-forward push reserves a new Test code.
set -euo pipefail
cd "$(dirname "$0")/.."

previous_ref="${1:?Pass the integration branch head before the push}"
version_file=qa/elsewhere-test-version-code
installed_baseline=1034

fail() {
  echo "$*" >&2
  exit 1
}

is_version_code() {
  [[ "$1" =~ ^[1-9][0-9]{0,9}$ ]] && (( $1 <= 2100000000 ))
}

git merge-base --is-ancestor "$previous_ref" HEAD ||
  fail "Test version allocation requires a fast-forward integration branch update."

current="$(git show "HEAD:$version_file")"
is_version_code "$current" || fail "Invalid Elsewhere Test version code: $current"

# Keep the high-water mark even if an intervening push lowered or removed it.
reservations="$(git log -m --full-history --diff-filter=AM --format=%H "$previous_ref" -- "$version_file")"
previous="$installed_baseline"
while IFS= read -r reservation; do
  [[ -n "$reservation" ]] || continue
  code="$(git show "$reservation:$version_file")"
  if is_version_code "$code" && (( code > previous )); then
    previous="$code"
  fi
done <<< "$reservations"

(( current >= previous )) ||
  fail "Elsewhere Test version code regressed from $previous to $current."
if (( current > previous )); then
  printf '%s\n' "$current"
fi
