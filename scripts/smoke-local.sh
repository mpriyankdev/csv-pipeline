#!/usr/bin/env bash
# Smoke test against the deployed stack on Floci. Uploads the "mixed" golden input (valid and invalid rows)
# and expects the deployed Lambda to produce EXACTLY the golden ledger and rejected files, with an unchanged
# DLQ. The same files drive the unit tests (app/src/test/resources/golden), so "correct" has one definition.
# Exit code 0 = pass. Reused by the CD pipeline in Phase 7.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export AWS_ACCESS_KEY_ID="${AWS_ACCESS_KEY_ID:-test}"
export AWS_SECRET_ACCESS_KEY="${AWS_SECRET_ACCESS_KEY:-test}"
export AWS_DEFAULT_REGION="${AWS_DEFAULT_REGION:-us-east-1}"
export AWS_ENDPOINT_URL="${AWS_ENDPOINT_URL:-http://localhost:4566}"
TIMEOUT="${TIMEOUT:-90}" # seconds; a cold start pulls the image and starts Spring
GOLDEN="$ROOT/app/src/test/resources/golden/mixed"

out() { tofu -chdir="$ROOT/infra/envs/local" output -raw "$1"; }
IN="$(out inbound_bucket)"; OUT="$(out outbound_bucket)"; DLQ="$(out file_events_dlq_url)"
DLQ="$AWS_ENDPOINT_URL/${DLQ#*://*/}"   # queue URLs use Floci's internal host name; reach it via localhost

RUN="smoke-$(date -u +%Y%m%d%H%M%S)"
SRC="incoming/smoke/$RUN/transactions.csv"
LEDGER="processed/smoke/$RUN/transactions.psv"
REJECTED="rejected/smoke/$RUN/transactions.rejected.csv"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT

dlq_count() {
  aws sqs get-queue-attributes --queue-url "$DLQ" --attribute-names ApproximateNumberOfMessages \
    --query 'Attributes.ApproximateNumberOfMessages' --output text
}
wait_for() {
  local key="$1" start; start=$(date +%s)
  until aws s3api head-object --bucket "$OUT" --key "$key" >/dev/null 2>&1; do
    (( $(date +%s) - start >= TIMEOUT )) && { echo "FAIL: s3://$OUT/$key not there after ${TIMEOUT}s"; exit 1; }
    sleep 1
  done
}
same_as_golden() { # <s3 key> <golden file>
  aws s3 cp "s3://$OUT/$1" "$WORK/actual" --quiet
  if ! cmp -s "$WORK/actual" "$2"; then
    echo "FAIL: s3://$OUT/$1 differs from $(basename "$2"):"; diff "$2" "$WORK/actual" || true; exit 1
  fi
  echo "ok      s3://$OUT/$1 == $(basename "$2")"
}

DLQ_BEFORE="$(dlq_count)"
echo "upload  s3://$IN/$SRC"
start=$(date +%s)
aws s3 cp "$GOLDEN/input.csv" "s3://$IN/$SRC" --quiet

wait_for "$LEDGER"; wait_for "$REJECTED"
echo "outputs after $(( $(date +%s) - start ))s"
same_as_golden "$LEDGER" "$GOLDEN/expected.psv"
same_as_golden "$REJECTED" "$GOLDEN/expected.rejected.csv"

DLQ_AFTER="$(dlq_count)"
[ "$DLQ_AFTER" = "$DLQ_BEFORE" ] || { echo "FAIL: DLQ grew from $DLQ_BEFORE to $DLQ_AFTER"; exit 1; }
echo "PASS"
