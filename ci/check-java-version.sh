#!/usr/bin/env bash
# Fails when the Java version the CI builds with differs from <java.version> in backend/pom.xml.
# Shared by GitHub Actions (.github/workflows/ci.yml) and the Jenkinsfile, so both apply the same rule.
# Call it with bash (the executable bit is not needed):
#   bash ci/check-java-version.sh <ci-java-version> [path/to/pom.xml]
set -eu

ci_java="${1:?usage: check-java-version.sh <ci-java-version> [pom.xml]}"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
pom="${2:-${root}/backend/pom.xml}"

pom_java=$(sed -n 's:.*<java.version>\(.*\)</java.version>.*:\1:p' "${pom}" | head -n 1)
echo "pom.xml java.version = '${pom_java}', CI Java version = '${ci_java}'"
if [ "${pom_java}" != "${ci_java}" ]; then
  echo "::error::CI builds with Java ${ci_java} but backend/pom.xml declares java.version ${pom_java}. Update the CI Java version (JAVA_VERSION in ci.yml and in the Jenkinsfile, the Jenkins image, the Dockerfile base images) together with the pom."
  exit 1
fi
