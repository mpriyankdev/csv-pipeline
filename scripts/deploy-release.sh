#!/usr/bin/env bash
# Deploy a CI release from Artifactory to the local environment on Floci (ADR 0014). Used by the CD pipeline;
# runs from a laptop too. scripts/deploy-local.sh stays the developer loop (working tree, -dirty tags).
#
#   scripts/deploy-release.sh [VERSION]      VERSION = 0.1.22, or "latest" (default)
#
# Environment:
#   ARTIFACTORY_USER, ARTIFACTORY_PASSWORD   required (laptop: set -a; . platform/.env; set +a)
#   ARTIFACTORY_URL                          default http://localhost:8081/artifactory (Jenkins: artifactory:8081)
#   AWS_ENDPOINT_URL                         default http://localhost:4566 (Jenkins: http://floci:4566)
#   SMOKE=0                                  skip the smoke test
#   DEPLOY_RESULT=<file>                     write key=value facts as they become known (version, git_sha,
#                                            image_*, previous, image, deployed, smoke): the CD pipeline reads them
#   IMAGE_SCAN=required                      fail if trivy is missing (default auto: warn and skip; CD: required)
#   IMAGE_SCAN_GATE=report                   never block on findings (rollbacks); default block
#   IMAGE_GATE_SEVERITY                      severities that block, default CRITICAL (e.g. HIGH,CRITICAL)
#   IMAGE_SCAN_REPORT=<file>                 where to write the full JSON report (CD archives it)
# Exit codes: 0 deployed (and smoke test passed), 1 deploy failed, 3 deployed but the smoke test failed.
#
# The tooling (this script) comes from the current checkout. The payload comes from the RELEASE's commit:
# Dockerfile, infrastructure, smoke test and golden files are extracted with `git archive <git.sha>`, so a
# release is always deployed with the code it was built and tested with (never old app + new infra).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export AWS_ACCESS_KEY_ID="${AWS_ACCESS_KEY_ID:-test}"
export AWS_SECRET_ACCESS_KEY="${AWS_SECRET_ACCESS_KEY:-test}"
export AWS_DEFAULT_REGION="${AWS_DEFAULT_REGION:-us-east-1}"
export AWS_ENDPOINT_URL="${AWS_ENDPOINT_URL:-http://localhost:4566}"
ARTIFACTORY_URL="${ARTIFACTORY_URL:-http://localhost:8081/artifactory}"
REPO=libs-release-local
GROUP_PATH=com/acmebank/csv-converter
FUNCTION=csv-converter
VERSION="${1:-latest}"

step() { printf '\n==> %s\n' "$*"; }
fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
# The password goes to curl through a config on stdin, never on a command line (visible in `ps`).
art() { printf 'user = "%s:%s"\n' "$ARTIFACTORY_USER" "$ARTIFACTORY_PASSWORD" | curl -sS -K - "$@"; }
awsq() { aws "$@" | tr -d '\r'; }   # Windows aws.exe prints CRLF
result() { [ -z "${DEPLOY_RESULT:-}" ] || echo "$1=$2" >> "$DEPLOY_RESULT"; }
[ -z "${DEPLOY_RESULT:-}" ] || : > "$DEPLOY_RESULT"

: "${ARTIFACTORY_USER:?set ARTIFACTORY_USER/ARTIFACTORY_PASSWORD (laptop: set -a; . platform/.env; set +a)}"
: "${ARTIFACTORY_PASSWORD:?}"
for tool in curl jq git tar docker tofu aws sha256sum; do command -v "$tool" >/dev/null || fail "$tool not found"; done

WORK="$(mktemp -d)"; IMAGE=""
cleanup() { [ -z "$IMAGE" ] || docker rmi -f "$IMAGE" >/dev/null 2>&1 || true; rm -rf "$WORK"; }
trap cleanup EXIT

step "Resolve release $VERSION"
if [ "$VERSION" = latest ]; then
  VERSION="$(art --fail "$ARTIFACTORY_URL/api/storage/$REPO/$GROUP_PATH" \
    | jq -r '.children[] | select(.folder) | .uri | ltrimstr("/")' \
    | grep -E '^[0-9]+\.[0-9]+\.[0-9]+$' | sort -V | tail -1)"
  [ -n "$VERSION" ] || fail "no release found in $REPO/$GROUP_PATH"
fi
# Only releases: a SNAPSHOT or any other qualifier was never through the CI gates on main.
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail "'$VERSION' is not a release version (MAJOR.MINOR.PATCH)"
ZIP_NAME="csv-converter-$VERSION-lambda.zip"
STORAGE="$ARTIFACTORY_URL/api/storage/$REPO/$GROUP_PATH/$VERSION/$ZIP_NAME"
code="$(art -o "$WORK/info.json" -w '%{http_code}' "$STORAGE")"
[ "$code" = 200 ] || fail "release $VERSION not found in $REPO (HTTP $code)"
EXPECTED_SHA256="$(jq -r '.checksums.sha256' "$WORK/info.json")"
GIT_SHA="$(art --fail "$STORAGE?properties=git.sha" | jq -r '.properties["git.sha"][0] // empty')"
[ -n "$GIT_SHA" ] || fail "release $VERSION has no git.sha property: not published by CI, refusing to deploy"
echo "  release $VERSION, commit $GIT_SHA, sha256 $EXPECTED_SHA256"
result version "$VERSION"; result git_sha "$GIT_SHA"

step "Download and verify the artifact"
art --fail -o "$WORK/$ZIP_NAME" "$ARTIFACTORY_URL/$REPO/$GROUP_PATH/$VERSION/$ZIP_NAME"
ACTUAL_SHA256="$(sha256sum "$WORK/$ZIP_NAME" | cut -d' ' -f1)"
[ "$ACTUAL_SHA256" = "$EXPECTED_SHA256" ] \
  || fail "checksum mismatch: downloaded $ACTUAL_SHA256, Artifactory says $EXPECTED_SHA256"
echo "  sha256 verified"

step "Extract the release's source (git archive $GIT_SHA)"
git -C "$ROOT" cat-file -e "$GIT_SHA^{commit}" 2>/dev/null || git -C "$ROOT" fetch -q origin "$GIT_SHA" \
  || fail "commit $GIT_SHA is not available locally or on origin"
mkdir -p "$WORK/src"
git -C "$ROOT" archive "$GIT_SHA" | tar -x -C "$WORK/src"
mkdir -p "$WORK/src/app/target" && mv "$WORK/$ZIP_NAME" "$WORK/src/app/target/"

step "Build the image"
REPO_URL="$(awsq ecr describe-repositories --repository-names "$FUNCTION" \
  --query 'repositories[0].repositoryUri' --output text)" || fail "ECR repository missing: apply infra/bootstrap"
TAG="${GIT_SHA:0:12}-$(date -u +%Y%m%d%H%M%S)"   # ADR 0008: unique and immutable, never latest
IMAGE="$REPO_URL:$TAG"
docker build -q -t "$IMAGE" \
  --build-arg VERSION="$VERSION" --build-arg GIT_SHA="$GIT_SHA" --build-arg ARTIFACT_SHA256="$ACTUAL_SHA256" \
  "$WORK/src/app" >/dev/null
echo "  $IMAGE"

step "Scan the image (Trivy), before it reaches ECR"
# Policy (ADR 0014): fixable findings at IMAGE_GATE_SEVERITY (default CRITICAL) block the deployment; fixable
# HIGH findings are counted (CD marks the build UNSTABLE) and reported. IMAGE_SCAN_GATE=report never blocks:
# for rollbacks, whose job is to restore service. CI already gated our own jars; this adds the base image's OS.
if ! command -v trivy >/dev/null; then
  [ "${IMAGE_SCAN:-auto}" = required ] && fail "trivy not found, and IMAGE_SCAN=required"
  echo "  WARNING: trivy is not installed here: image NOT scanned (the CD pipeline always scans)"
  result image_scan skipped
else
  REPORT="${IMAGE_SCAN_REPORT:-$WORK/image-scan.json}"
  trivy image --quiet --scanners vuln --ignore-unfixed --format json --output "$REPORT" "$IMAGE"
  count() { jq --arg s "$1" '[.Results[]?.Vulnerabilities[]? | select(.Severity == $s)] | length' "$REPORT"; }
  CRITICAL="$(count CRITICAL)"; HIGH="$(count HIGH)"
  echo "  fixable vulnerabilities: CRITICAL $CRITICAL, HIGH $HIGH"
  result image_critical "$CRITICAL"; result image_high "$HIGH"
  GATE_SEVERITY="${IMAGE_GATE_SEVERITY:-CRITICAL}"
  if ! trivy image --quiet --scanners vuln --ignore-unfixed --severity "$GATE_SEVERITY" --exit-code 1 \
       --format table "$IMAGE"; then
    if [ "${IMAGE_SCAN_GATE:-block}" = report ]; then
      echo "  WARNING: fixable $GATE_SEVERITY findings, deploying anyway (IMAGE_SCAN_GATE=report)"
    else
      result image_scan blocked
      fail "image has fixable $GATE_SEVERITY vulnerabilities: not pushed, nothing deployed"
    fi
  fi
  result image_scan passed
fi

step "Push to ECR"
# Docker commands run on the host's daemon, which reaches Floci as localhost:4566 (also from inside Jenkins).
awsq ecr get-login-password | docker login -u AWS --password-stdin "${REPO_URL%%/*}" >/dev/null
docker push -q "$IMAGE" >/dev/null
docker rmi -f "$IMAGE" >/dev/null   # Floci must pull from ECR like Lambda does, not use the local copy

step "Deploy (tofu apply, the release's infra/envs/local)"
PREVIOUS="$(awsq lambda list-tags --resource "$(awsq lambda get-function --function-name "$FUNCTION" \
  --query Configuration.FunctionArn --output text 2>/dev/null)" --query 'Tags."app.version"' --output text 2>/dev/null || true)"
case "$PREVIOUS" in None|unknown|"") PREVIOUS="" ;; esac   # the CLI prints None for a missing tag
echo "  currently deployed: ${PREVIOUS:-none}"
result previous "$PREVIOUS"; result image "$IMAGE"
# TF_VAR_*: a release older than a variable simply ignores it (a -var would be an error there).
export TF_VAR_aws_endpoint="$AWS_ENDPOINT_URL" TF_VAR_app_version="$VERSION" TF_VAR_app_git_sha="$GIT_SHA"
[ -n "${TF_PLUGIN_CACHE_DIR:-}" ] && mkdir -p "$TF_PLUGIN_CACHE_DIR"
tofu -chdir="$WORK/src/infra/envs/local" init -input=false -no-color >/dev/null
tofu -chdir="$WORK/src/infra/envs/local" apply -input=false -auto-approve -no-color -var "image_tag=$TAG" \
  > "$WORK/apply.log" 2>&1 || { cat "$WORK/apply.log"; fail "tofu apply failed"; }
grep -E '^(  # |Plan:|Apply complete)' "$WORK/apply.log" || true   # the summary; the full log only on failure
DEPLOYED="$(awsq lambda get-function --function-name "$FUNCTION" --query Code.ImageUri --output text)"
[ "$DEPLOYED" = "$IMAGE" ] || fail "the function runs $DEPLOYED, expected $IMAGE"
result deployed true

printf '\n==> Deployed %s (was %s)\n  commit    %s\n  image     %s\n  artifact  sha256:%s\n' \
  "$VERSION" "${PREVIOUS:-none}" "$GIT_SHA" "$IMAGE" "$ACTUAL_SHA256"

if [ "${SMOKE:-1}" != 0 ]; then
  step "Smoke test (the release's own scripts/smoke-local.sh and golden files)"
  "$WORK/src/scripts/smoke-local.sh" || { result smoke failed; echo "SMOKE TEST FAILED for $VERSION" >&2; exit 3; }
  result smoke passed
fi
