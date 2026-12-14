#!/usr/bin/env bash
# Publish the Lambda zip to Artifactory (ADR 0006, ADR 0013). Run by CI on main, after every gate has passed.
#
#   VERSION=0.1.42 GIT_SHA=<commit> ARTIFACTORY_USER=.. ARTIFACTORY_PASSWORD=.. [BUILD_URL=..] scripts/publish-artifact.sh
#
# Releases are immutable: the deployer may not overwrite or delete (Artifactory permission ci-deploy). So:
#   version absent                -> upload (Artifactory checks the SHA-256 header), then read back and verify
#   present, same git.sha         -> "already published": a rebuild of the same commit, nothing to do
#   present, different git.sha    -> fail: one version must never mean two commits (e.g. after a force-push)
set -euo pipefail

: "${VERSION:?}" "${GIT_SHA:?}" "${ARTIFACTORY_USER:?}" "${ARTIFACTORY_PASSWORD:?}"
ARTIFACTORY_URL="${ARTIFACTORY_URL:-http://artifactory:8081/artifactory}"
REPO="${PUBLISH_REPO:-libs-release-local}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

ZIP="$ROOT/app/target/csv-converter-$VERSION-lambda.zip"
[ -f "$ZIP" ] || { echo "Missing $ZIP: was the build run with -Drevision=$VERSION?" >&2; exit 2; }
# What happened, for the caller (CI triggers CD only for a fresh release): published | already-published
STATUS_FILE="$ROOT/app/target/publish-status"
rm -f "$STATUS_FILE"
PATH_IN_REPO="com/acmebank/csv-converter/$VERSION/csv-converter-$VERSION-lambda.zip"
STORAGE="$ARTIFACTORY_URL/api/storage/$REPO/$PATH_IN_REPO"

# The password goes to curl through a config on stdin: never on a command line (visible in `ps`).
art() { printf 'user = "%s:%s"\n' "$ARTIFACTORY_USER" "$ARTIFACTORY_PASSWORD" | curl -sS -K - "$@"; }

sha256=$(sha256sum "$ZIP" | cut -d' ' -f1)
sha1=$(sha1sum "$ZIP" | cut -d' ' -f1)
echo "Artifact: $REPO/$PATH_IN_REPO"
echo "  sha256 $sha256, commit $GIT_SHA"

code=$(art -o /dev/null -w '%{http_code}' "$STORAGE")
case "$code" in
  200)
    published_sha=$(art "$STORAGE?properties=git.sha" | jq -r '.properties["git.sha"][0] // "none"')
    if [ "$published_sha" = "$GIT_SHA" ]; then
      echo "Already published from this commit: nothing to do (releases are immutable)."
      echo already-published > "$STATUS_FILE"
      exit 0
    fi
    echo "ERROR: $VERSION is already published from commit $published_sha, not $GIT_SHA." >&2
    echo "A version must identify exactly one commit. Was main's history rewritten?" >&2
    exit 1 ;;
  404) ;;
  *) echo "ERROR: unexpected HTTP $code from $STORAGE" >&2; exit 1 ;;
esac

# Properties travel as matrix parameters in the same request, so the artifact never exists without them.
enc() { jq -rn --arg v "$1" '$v|@uri'; }
props=";git.sha=$(enc "$GIT_SHA");build.url=$(enc "${BUILD_URL:-local}");build.number=$(enc "${BUILD_NUMBER:-0}")"
echo "Uploading..."
art --fail-with-body -o /dev/null -X PUT -T "$ZIP" \
  -H "X-Checksum-Sha256: $sha256" -H "X-Checksum-Sha1: $sha1" \
  "$ARTIFACTORY_URL/$REPO/$PATH_IN_REPO$props"

# Trust, but verify: what is stored now is what we built, with its properties.
info=$(art "$STORAGE")
stored=$(jq -r '.checksums.sha256' <<<"$info")
stored_sha=$(art "$STORAGE?properties=git.sha" | jq -r '.properties["git.sha"][0] // "none"')
if [ "$stored" != "$sha256" ] || [ "$stored_sha" != "$GIT_SHA" ]; then
  echo "ERROR: verification failed (stored sha256 $stored, git.sha $stored_sha)" >&2
  exit 1
fi
echo "Published and verified: $(jq -r '.downloadUri' <<<"$info")"
echo published > "$STATUS_FILE"
