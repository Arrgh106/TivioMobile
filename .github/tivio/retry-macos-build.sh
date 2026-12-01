#!/usr/bin/env bash
# Starts a GitHub Actions workflow and keeps restarting it until a macOS runner
# picks the job up. macOS arm64 runners are often short on capacity: when a job is
# not picked up within the first minute, it usually is not picked up at all, so a
# fresh request is the faster way. A new dispatch replaces the waiting run through
# the workflow's concurrency group, so nothing has to be cancelled by hand.
#
# Usage:
#   .github/tivio/retry-macos-build.sh <workflow file> <branch> [max attempts] [wait seconds] [-f key=value ...]
# Examples:
#   .github/tivio/retry-macos-build.sh tivio-ios.yml tivio/branding 30 60 -f configuration=Debug
#   .github/tivio/retry-macos-build.sh tivio-tvos-core.yml tivio/tvos-core 30 60
#
# Needs the GitHub CLI (gh), signed in with access to the repository.
set -uo pipefail

WORKFLOW=${1:?workflow file, e.g. tivio-ios.yml}
BRANCH=${2:?branch, e.g. tivio/branding}
MAX=${3:-30}
WAIT=${4:-60}
shift $(( $# < 4 ? $# : 4 ))
INPUTS=("$@")
REPO=${TIVIO_REPO:-Arrgh106/TivioMobile}

latest_run() {
  gh run list -R "$REPO" --workflow "$WORKFLOW" --branch "$BRANCH" --event workflow_dispatch \
    --limit 1 --json databaseId --jq '.[0].databaseId // empty'
}

# Status of the run's (first) job: queued until a runner picks it up.
job_status() {
  gh run view "$1" -R "$REPO" --json jobs --jq '.jobs[0].status // "queued"'
}

for attempt in $(seq 1 "$MAX"); do
  before=$(latest_run)
  gh workflow run "$WORKFLOW" -R "$REPO" --ref "$BRANCH" "${INPUTS[@]}" >/dev/null || exit 1
  run=""
  for _ in $(seq 1 30); do
    run=$(latest_run)
    [ -n "$run" ] && [ "$run" != "$before" ] && break
    sleep 2
  done
  echo "$(date -u +%H:%M:%S) attempt $attempt/$MAX: run $run started"

  waited=0
  status=queued
  while [ "$waited" -lt "$WAIT" ]; do
    sleep 10; waited=$(( waited + 10 ))
    status=$(job_status "$run")
    [ "$status" != "queued" ] && [ "$status" != "waiting" ] && break
  done

  if [ "$status" = "queued" ] || [ "$status" = "waiting" ]; then
    echo "  no runner after ${WAIT}s, restarting"
    continue
  fi

  echo "  runner acquired (job $status), waiting for the build to finish"
  until [ "$(gh run view "$run" -R "$REPO" --json status --jq .status)" = completed ]; do sleep 60; done
  conclusion=$(gh run view "$run" -R "$REPO" --json conclusion --jq .conclusion)
  echo "$(date -u +%H:%M:%S) run $run finished: $conclusion"
  echo "  https://github.com/$REPO/actions/runs/$run"
  [ "$conclusion" = success ] && exit 0
  exit 1
done
echo "GAVE UP: no runner after $MAX attempts"
exit 2
