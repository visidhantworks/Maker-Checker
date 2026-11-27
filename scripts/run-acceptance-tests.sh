#!/usr/bin/env bash
# Runs the existing automated test suite and creates a combined report.
# Oracle-backed integration tests require the configured Oracle test database to be running.
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

if [[ ! -x ./mvnw ]]; then
  echo "ERROR: Maven wrapper ./mvnw is missing or not executable." >&2
  exit 2
fi

printf '\n== Maker-Checker automated acceptance test run ==\n'
printf 'Project: %s\n' "$ROOT"
printf 'Started: %s\n\n' "$(date '+%Y-%m-%d %H:%M:%S %z')"

# Keep the test exit code but still generate the report after a failing build.
set +e
./mvnw clean verify
MVN_EXIT=$?
set -e

python3 scripts/summarize-acceptance-results.py || REPORT_EXIT=$?
REPORT_EXIT=${REPORT_EXIT:-0}

printf '\nMaven exit code: %s\n' "$MVN_EXIT"
printf 'Report: target/acceptance-report.md\n'
if [[ "$MVN_EXIT" -ne 0 ]]; then
  exit "$MVN_EXIT"
fi
exit "$REPORT_EXIT"
