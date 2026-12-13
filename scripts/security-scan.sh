#!/usr/bin/env bash
# Security gates with Trivy (ADR 0013). Run after the build: the dependency scan reads app/target/lib,
# i.e. the jars that actually ship, not what pom.xml says.
#   Gate:   HIGH and CRITICAL fail the build (vulnerabilities only when a fixed version exists).
#   Report: findings of every severity (vulnerabilities: those with a fix), as JSON in app/target/security/
#           (archived by CI).
# Exceptions are inline, on the resource, with a reason and an expiry: #trivy:ignore:<ID>:exp:YYYY-MM-DD (colon form;
# the [exp:...] bracket form is silently treated as "never expires").
# Locally (Trivy is only in the Jenkins image; run ./mvnw clean verify first), see runbook -> Phase 6:
#   MSYS_NO_PATHCONV=1 docker run --rm --entrypoint scripts/security-scan.sh -v "C:/dev/csv-pipeline:/src" -w /src \
#     -e TRIVY_CACHE_DIR=/tmp/trivy acme/jenkins:local
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
OUT=app/target/security
mkdir -p "$OUT"
[ -d app/target/lib ] || { echo "app/target/lib missing: build first (mvn verify)" >&2; exit 2; }

# --offline-scan (rootfs/fs only; config has no such flag): never resolve dependencies from Maven Central.
# Trivy would otherwise fetch POMs and can get the IP rate-limited. The databases are still downloaded.
OFFLINE=--offline-scan
COMMON=(--quiet)
GATE=(--severity HIGH,CRITICAL --exit-code 1)
SKIP=(--skip-dirs app/target --skip-dirs '**/.terraform')

failed=()
gate() {   # gate <name> <trivy args...>: gated table in the log, then the full JSON report
  local name=$1; shift
  echo "== $name"
  trivy "$@" "${COMMON[@]}" "${GATE[@]}" --format table || failed+=("$name")
  trivy "$@" "${COMMON[@]}" --format json --output "$OUT/trivy-$name.json"
}

gate dependencies rootfs "$OFFLINE" --scanners vuln --ignore-unfixed app/target/lib
gate infrastructure config infra
gate secrets fs "$OFFLINE" --scanners secret --secret-config trivy-secret.yaml "${SKIP[@]}" .

if [ ${#failed[@]} -gt 0 ]; then
  echo "FAILED security gates: ${failed[*]} (reports: $OUT)" >&2
  exit 1
fi
echo "All security gates passed (reports: $OUT)."
