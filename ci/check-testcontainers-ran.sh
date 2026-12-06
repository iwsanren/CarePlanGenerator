#!/usr/bin/env bash
# Fails when the Testcontainers tests (*PostgresTest) did not really run.
#
# The *PostgresTest classes use Testcontainers with disabledWithoutDocker = true, which SKIPS them (green build) when
# Docker is not reachable. This looks at the surefire reports after `mvn verify` and fails if there is no report for
# a *PostgresTest class, if one ran no tests, or if one skipped any.
# Shared by GitHub Actions (.github/workflows/ci.yml) and the Jenkinsfile. Call it with bash (no executable bit needed):
#   bash ci/check-testcontainers-ran.sh [surefire-reports-directory]     (default: backend/target/surefire-reports)
set -eu

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
reports_dir="${1:-${root}/backend/target/surefire-reports}"

shopt -s nullglob
reports=("${reports_dir}"/TEST-*PostgresTest.xml)
if [ "${#reports[@]}" -eq 0 ]; then
  echo "::error::No *PostgresTest reports found in ${reports_dir}; the Testcontainers tests did not run."
  exit 1
fi
failed=0
for report in "${reports[@]}"; do
  suite=$(grep -m 1 '<testsuite ' "${report}" || true)
  tests=$(echo "${suite}" | grep -o ' tests="[0-9]*"' | grep -o '[0-9]*' || true)
  skipped=$(echo "${suite}" | grep -o ' skipped="[0-9]*"' | grep -o '[0-9]*' || true)
  echo "$(basename "${report}"): tests=${tests:-?} skipped=${skipped:-?}"
  if [ -z "${tests}" ] || [ "${tests}" -eq 0 ] || [ "${skipped:-1}" -ne 0 ]; then
    echo "::error::${report} ran no tests or skipped some; Testcontainers did not execute as expected."
    failed=1
  fi
done
exit "${failed}"
