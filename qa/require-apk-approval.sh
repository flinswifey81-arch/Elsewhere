#!/usr/bin/env bash
# Fail closed before APK assembly/signing. The reference records actual owner
# approval; this script cannot authenticate a chat message or approve work.
set -euo pipefail
fail() { printf 'APK approval gate: %s\n' "$1" >&2; exit 1; }
[[ "${GITHUB_EVENT_NAME:-}" == workflow_dispatch ]] || fail 'manual dispatch required'
[[ "${GITHUB_RUN_ATTEMPT:-}" == 1 ]] || fail 'reruns require a fresh approved dispatch'
[[ "${APPROVED_SOURCE_SHA:-}" =~ ^[0-9a-f]{40}$ ]] || fail 'missing or invalid approved commit'
[[ "${GITHUB_SHA:-}" == "$APPROVED_SOURCE_SHA" ]] || fail 'approved commit differs from workflow commit'
[[ "$(git rev-parse HEAD)" == "$APPROVED_SOURCE_SHA" ]] || fail 'checkout differs from approved commit'
reference="${OWNER_APPROVAL_REFERENCE:-}"
[[ -n "${reference//[[:space:]]/}" ]] || fail 'missing owner approval reference'
if [[ "$#" != 0 ]]; then
  [[ "$#" == 1 && -n "${GITHUB_ENV:-}" ]] || fail 'missing job environment'
  [[ "$1" =~ ^:[a-zA-Z0-9:]+(\ :[a-zA-Z0-9:]+)*$ ]] || fail 'invalid packaging task scope'
  [[ "$reference" != *$'\n'* && "$reference" != *$'\r'* ]] || fail 'approval reference must fit on one line'
  {
    printf 'APPROVED_SOURCE_SHA=%s\n' "$APPROVED_SOURCE_SHA"
    printf 'OWNER_APPROVAL_REFERENCE=%s\n' "$reference"
    printf 'ELSEWHERE_APPROVED_APK_TASKS=%s\n' "$1"
  } >> "$GITHUB_ENV"
fi
printf 'Candidate approval input validated for %s. Actual owner approval must be recorded before dispatch.\n' "$APPROVED_SOURCE_SHA"
