#!/usr/bin/env bash
set -euo pipefail

checker="$(cd "$(dirname "$0")" && pwd)/check-elsewhere-test-version.sh"
fixture="$(mktemp -d)"
trap 'rm -rf "$fixture"' EXIT
cd "$fixture"
git init -q
git config user.name 'Elsewhere Test Fixture'
git config user.email 'fixture@example.invalid'
mkdir qa
cp "$checker" qa/
git add qa
git commit -qm 'Initial integration history'
baseline="$(git rev-parse HEAD)"

reserve() {
  printf '%s\n' "$1" > qa/elsewhere-test-version-code
  git add qa/elsewhere-test-version-code
  git commit -qm "Reserve $1"
}

check() {
  local actual
  actual="$(bash qa/check-elsewhere-test-version.sh "$1")"
  [[ "$actual" == "$2" ]] || {
    printf 'Expected reservation <%s>, got <%s>\n' "$2" "$actual" >&2
    exit 1
  }
}

reject() {
  if bash qa/check-elsewhere-test-version.sh "$1" > failure.log 2>&1; then
    echo 'Accepted an invalid Test version reservation' >&2
    exit 1
  fi
  grep -F "$2" failure.log
}

reserve 1035
first="$(git rev-parse HEAD)"
check "$baseline" 1035
git commit -q --allow-empty -m 'Ordinary source push'
check "$first" ''
before="$(git rev-parse HEAD)"
reserve 1034
reject "$before" 'regressed from 1035 to 1034'
before="$(git rev-parse HEAD)"
reserve 1035
check "$before" ''
before="$(git rev-parse HEAD)"
reserve 1036
check "$before" 1036
before="$(git rev-parse HEAD)"
git rm -q qa/elsewhere-test-version-code
git commit -qm 'Remove the version file'
reject "$before" 'qa/elsewhere-test-version-code'
before="$(git rev-parse HEAD)"
reserve 1035
reject "$before" 'regressed from 1036 to 1035'
before="$(git rev-parse HEAD)"
reserve 0x410
reject "$before" 'Invalid Elsewhere Test version code'
before="$(git rev-parse HEAD)"
reserve 1037
check "$before" 1037
echo 'Test version reservation checks passed.'
