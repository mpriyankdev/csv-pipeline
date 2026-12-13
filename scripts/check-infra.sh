#!/usr/bin/env bash
# Static checks of all OpenTofu code (ADR 0012, ADR 0013): formatting, validation and the tofu test suites.
# Needs neither Floci nor AWS: backends are skipped and the tests use a mocked provider.
# Used by the CI pipeline; run it locally before pushing infra changes.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT/infra"

# Providers are downloaded once per machine, not once per root (TF_PLUGIN_CACHE_DIR must exist if set).
[ -n "${TF_PLUGIN_CACHE_DIR:-}" ] && mkdir -p "$TF_PLUGIN_CACHE_DIR"

echo "== tofu fmt -check"
tofu fmt -check -recursive -diff

failed=()
for dir in bootstrap modules/* envs/*; do
  echo "== $dir"
  # -backend=false: no state is touched; the lock file pins the provider exactly as in a real init.
  if tofu -chdir="$dir" init -backend=false -input=false -no-color >/dev/null \
     && tofu -chdir="$dir" validate -no-color \
     && tofu -chdir="$dir" test -no-color; then
    :
  else
    failed+=("$dir")
  fi
done

# Every root is checked even after a failure, so one run shows all problems.
if [ ${#failed[@]} -gt 0 ]; then
  echo "FAILED: ${failed[*]}" >&2
  exit 1
fi
echo "All infrastructure checks passed."
