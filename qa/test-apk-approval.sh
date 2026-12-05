#!/usr/bin/env bash
# Local synthetic fixture. Never starts Gradle, CI, or an APK build.
set -euo pipefail
checker="$(cd "$(dirname "$0")" && pwd)/require-apk-approval.sh"
fixture="$(mktemp -d)"
trap 'rm -rf "$fixture"' EXIT
cd "$fixture"
git init -q
git config user.name 'Approval Fixture'
git config user.email 'fixture@example.invalid'
git commit -q --allow-empty -m fixture
bash -n "$checker"
export GITHUB_EVENT_NAME=workflow_dispatch GITHUB_RUN_ATTEMPT=1
export APPROVED_SOURCE_SHA="$(git rev-parse HEAD)"
export GITHUB_SHA="$APPROVED_SOURCE_SHA" OWNER_APPROVAL_REFERENCE='synthetic test fixture only'
reject() {
  if env "$@" bash "$checker" > result.log 2>&1; then
    echo 'Approval gate unexpectedly accepted invalid input' >&2
    exit 1
  fi
  cat result.log
}
bash "$checker"
reject GITHUB_EVENT_NAME=push
reject GITHUB_EVENT_NAME=pull_request
reject GITHUB_RUN_ATTEMPT=2
reject APPROVED_SOURCE_SHA=''
reject APPROVED_SOURCE_SHA=1234
reject GITHUB_SHA=0000000000000000000000000000000000000000
reject OWNER_APPROVAL_REFERENCE='   '
reject -u OWNER_APPROVAL_REFERENCE
reject APPROVED_SOURCE_SHA=0000000000000000000000000000000000000000 GITHUB_SHA=0000000000000000000000000000000000000000
echo '10 synthetic approval-gate checks passed (no APK).'

export GITHUB_ENV="$fixture/github.env"
bash "$checker" ':app:packageDebug :app:packageDebugAndroidTest'
diff -u - "$GITHUB_ENV" <<EOF
APPROVED_SOURCE_SHA=$APPROVED_SOURCE_SHA
OWNER_APPROVAL_REFERENCE=$OWNER_APPROVAL_REFERENCE
ELSEWHERE_APPROVED_APK_TASKS=:app:packageDebug :app:packageDebugAndroidTest
EOF
cp "$GITHUB_ENV" expected.env
if OWNER_APPROVAL_REFERENCE=$'fixture\nOTHER=value' bash "$checker" ':app:packageDebug'; then
  echo 'Approval gate accepted a multiline environment value' >&2
  exit 1
fi
if bash "$checker" ':app:packageDebug *'; then
  echo 'Approval gate accepted an invalid task scope' >&2
  exit 1
fi
cmp expected.env "$GITHUB_ENV"
echo '3 synthetic CI environment checks passed (no APK).'
