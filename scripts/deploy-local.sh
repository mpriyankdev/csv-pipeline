#!/usr/bin/env bash
# Build, package and deploy csv-converter to Floci in one command.
# Stand-in for the Jenkins CD pipeline (Phase 7), which will run the same steps.
#
#   scripts/deploy-local.sh              # build + test + image + push + tofu apply
#   SKIP_TESTS=1 scripts/deploy-local.sh # skip unit tests (still packages)
#
# Prerequisite: the platform is running (cd platform && docker compose up -d).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export AWS_ACCESS_KEY_ID="${AWS_ACCESS_KEY_ID:-test}"
export AWS_SECRET_ACCESS_KEY="${AWS_SECRET_ACCESS_KEY:-test}"
export AWS_DEFAULT_REGION="${AWS_DEFAULT_REGION:-us-east-1}"
export AWS_ENDPOINT_URL="${AWS_ENDPOINT_URL:-http://localhost:4566}"

step() { printf '\n==> %s\n' "$*"; }
fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

step "Preflight"
for tool in docker tofu aws git; do command -v "$tool" >/dev/null || fail "$tool not found on PATH"; done
curl -sf -m 5 "$AWS_ENDPOINT_URL/_floci/health" | grep -q '"UP"' \
  || fail "Floci is not healthy at $AWS_ENDPOINT_URL (cd platform && docker compose up -d)"

step "Bootstrap stack (ECR repository, remote-state bucket)"
tofu -chdir="$ROOT/infra/bootstrap" init -input=false >/dev/null
tofu -chdir="$ROOT/infra/bootstrap" apply -input=false -auto-approve
REPO_URL="$(tofu -chdir="$ROOT/infra/bootstrap" output -raw ecr_repository_url)"

step "Build and test (mvn clean verify)"
# clean: copy-dependencies never deletes stale jars from target/lib, so every packaged build starts clean.
# Skipping tests also skips the JaCoCo coverage gate (no tests = no coverage data = a failed check).
(cd "$ROOT/app" && ./mvnw -B -q clean verify ${SKIP_TESTS:+-DskipTests -Djacoco.skip=true})
ZIP="$(ls "$ROOT"/app/target/csv-converter-*-lambda.zip)"
VERSION="$(basename "$ZIP" | sed -E 's/^csv-converter-(.*)-lambda\.zip$/\1/')"
ZIP_SHA256="$(sha256sum "$ZIP" | cut -d' ' -f1)"

# Unique, immutable tag per build: <git-sha>[-dirty]-<utc-timestamp>. A reused tag (e.g. latest) would not
# change image_uri, so tofu would see "no changes" and the Lambda would keep running the old code.
GIT_SHA="$(git -C "$ROOT" rev-parse --short=12 HEAD)"
# Honest traceability for local builds: both the app and the infrastructure are deployed from the working tree.
git -C "$ROOT" diff --quiet HEAD -- app infra || GIT_SHA="${GIT_SHA}-dirty"
TAG="${GIT_SHA}-$(date -u +%Y%m%d%H%M%S)"
IMAGE="$REPO_URL:$TAG"

step "Build image $IMAGE"
docker build -q -t "$IMAGE" \
  --build-arg VERSION="$VERSION" --build-arg GIT_SHA="$GIT_SHA" --build-arg ARTIFACT_SHA256="$ZIP_SHA256" \
  "$ROOT/app" >/dev/null

step "Push to ECR"
REGISTRY="${REPO_URL%%/*}"
aws ecr get-login-password | docker login -u AWS --password-stdin "$REGISTRY" >/dev/null
docker push -q "$IMAGE" >/dev/null
# Drop the local copy so Floci really pulls from ECR, like Lambda does (otherwise it may use the local cache).
docker rmi -f "$IMAGE" >/dev/null

step "Deploy (tofu apply infra/envs/local, image_tag=$TAG)"
# State is remote (s3://local-acme-tfstate, ADR 0007). A local state file here would be stale or from before
# the migration: stop rather than risk anyone applying against it.
ls "$ROOT"/infra/envs/local/terraform.tfstate* >/dev/null 2>&1   && fail "local state file in infra/envs/local: state is remote now (see runbook: remote state)"
tofu -chdir="$ROOT/infra/envs/local" init -input=false >/dev/null
# The function's tags tell the truth: a laptop build is a SNAPSHOT (and -dirty if uncommitted), not a release.
tofu -chdir="$ROOT/infra/envs/local" apply -input=false -auto-approve -var "image_tag=$TAG" \
  -var "app_version=$VERSION" -var "app_git_sha=$GIT_SHA"

step "Deployed"
printf '  version   %s\n  image     %s\n  artifact  sha256:%s\n' "$VERSION" "$IMAGE" "$ZIP_SHA256"
printf '  smoke     scripts/smoke-local.sh\n'
