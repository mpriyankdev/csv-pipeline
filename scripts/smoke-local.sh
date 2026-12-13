#!/usr/bin/env bash
# Smoke test against the deployed stack on Floci: upload a CSV, expect the .psv within a timeout,
# expect nothing in the DLQ. Exit code 0 = pass. Reused by the CD pipeline in Phase 7.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export AWS_ACCESS_KEY_ID="${AWS_ACCESS_KEY_ID:-test}"
export AWS_SECRET_ACCESS_KEY="${AWS_SECRET_ACCESS_KEY:-test}"
export AWS_DEFAULT_REGION="${AWS_DEFAULT_REGION:-us-east-1}"
export AWS_ENDPOINT_URL="${AWS_ENDPOINT_URL:-http://localhost:4566}"
TIMEOUT="${TIMEOUT:-90}" # seconds; a cold start pulls the image and starts Spring

out() { tofu -chdir="$ROOT/infra/envs/local" output -raw "$1"; }
IN="$(out inbound_bucket)"; OUT="$(out outbound_bucket)"; DLQ="$(out file_events_dlq_url)"
DLQ="$AWS_ENDPOINT_URL/${DLQ#*://*/}"   # queue URLs use Floci's internal host name; reach it via localhost

RUN="smoke-$(date -u +%Y%m%d%H%M%S)"
SRC="incoming/smoke/$RUN/sample.csv"
DST="processed/smoke/$RUN/sample.psv"

dlq_count() {
  aws sqs get-queue-attributes --queue-url "$DLQ" --attribute-names ApproximateNumberOfMessages \
    --query 'Attributes.ApproximateNumberOfMessages' --output text
}
DLQ_BEFORE="$(dlq_count)"

echo "upload  s3://$IN/$SRC"
aws s3 cp "$ROOT/scripts/fixtures/sample.csv" "s3://$IN/$SRC" --quiet

start=$(date +%s)
until aws s3api head-object --bucket "$OUT" --key "$DST" >/dev/null 2>&1; do
  (( $(date +%s) - start >= TIMEOUT )) && { echo "FAIL: s3://$OUT/$DST not there after ${TIMEOUT}s"; exit 1; }
  sleep 1
done
echo "output  s3://$OUT/$DST after $(( $(date +%s) - start ))s"

DLQ_AFTER="$(dlq_count)"
[ "$DLQ_AFTER" = "$DLQ_BEFORE" ] || { echo "FAIL: DLQ grew from $DLQ_BEFORE to $DLQ_AFTER"; exit 1; }
echo "PASS"
