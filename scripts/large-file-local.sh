#!/usr/bin/env bash
# Large-file check against the deployed stack on Floci (NFR1): generates a CSV of SIZE_MB megabytes
# (every 1000th row has an invalid amount), uploads it and waits for the job record.
# Phase 4: 200 MB with the default 512 MB /tmp proves the outputs are streamed (nothing on disk).
# Phase 9 runs it with SIZE_MB=1024 for the performance baseline.
#   usage: [ROW_STYLE=narrow] scripts/large-file-local.sh [SIZE_MB]      (default 200)
#   ROW_STYLE=wide (default, ~107 bytes/row) or narrow: the shortest valid rows (~61 bytes, ~17.6 M rows per GB),
#   the worst case for memory (one duplicate-table entry per row) and for time (per-row cost).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export AWS_ACCESS_KEY_ID="${AWS_ACCESS_KEY_ID:-test}"
export AWS_SECRET_ACCESS_KEY="${AWS_SECRET_ACCESS_KEY:-test}"
export AWS_DEFAULT_REGION="${AWS_DEFAULT_REGION:-us-east-1}"
export AWS_ENDPOINT_URL="${AWS_ENDPOINT_URL:-http://localhost:4566}"
SIZE_MB="${1:-200}"
ROW_STYLE="${ROW_STYLE:-wide}"
TIMEOUT="${TIMEOUT:-600}"

out() { tofu -chdir="$ROOT/infra/envs/local" output -raw "$1"; }
IN="$(out inbound_bucket)"; OUT="$(out outbound_bucket)"; TABLE="$(out jobs_table)"
RUN="large-$(date -u +%Y%m%d%H%M%S)"
KEY="incoming/load/$RUN/transactions-${SIZE_MB}mb-$ROW_STYLE.csv"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
FILE="$WORK/input.csv"

echo "generate ${SIZE_MB} MB ..."
awk -v target=$(( SIZE_MB * 1024 * 1024 )) -v style="$ROW_STYLE" 'BEGIN {
  print "transaction_id,account_iban,booking_date,value_date,amount,currency,direction,counterparty_name,reference"
  for (i = 0; bytes < target; i++) {
    if (style == "narrow") {
      # Shortest valid row (~61 bytes): 8-char id, Norwegian IBAN (15 chars), 1-digit amount, empty optionals
      amount = (i % 1000 == 999) ? "-1" : (i % 9 + 1)
      line = sprintf("%08d,NO9386011117947,2026-12-01,2026-12-02,%s,EUR,DEBIT,,", i, amount)
    } else {
      amount = (i % 1000 == 999) ? "-1.00" : sprintf("%d.%02d", i % 99999 + 1, i % 100)
      line = sprintf("TX-%010d,DE89370400440532013000,2026-12-01,2026-12-02,%s,EUR,%s,Counterparty %d,Invoice %d", \
                     i, amount, (i % 2 ? "CREDIT" : "DEBIT"), i % 5000, i)
    }
    print line; bytes += length(line) + 1
  }
}' > "$FILE"
ROWS=$(( $(wc -l < "$FILE") - 1 ))
echo "rows    $ROWS  ($(du -m "$FILE" | cut -f1) MB)"

echo "upload  s3://$IN/$KEY"
aws s3 cp "$FILE" "s3://$IN/$KEY" --quiet
ETAG="$(aws s3api head-object --bucket "$IN" --key "$KEY" --query ETag --output text | tr -d '"')"
JOB="$IN/$KEY#$ETAG"
job() { aws dynamodb get-item --table-name "$TABLE" --consistent-read --key "{\"jobId\":{\"S\":\"$JOB\"}}" \
          --query "Item.$1.*" --output text; }

start=$(date +%s)
until [ "$(job notified)" = "True" ]; do
  (( $(date +%s) - start >= TIMEOUT )) && { echo "FAIL: not finished after ${TIMEOUT}s (status $(job status), attempt $(job attempt))"; exit 1; }
  sleep 2
done

STATUS="$(job status)"; READ="$(job rowsRead)"; VALID="$(job rowsValid)"; REJECTED="$(job rowsRejected)"
echo "job     $STATUS read=$READ valid=$VALID rejected=$REJECTED attempt=$(job attempt)"
echo "time    $(job startedAt) -> $(job finishedAt)"
LEDGER="processed/load/$RUN/transactions-${SIZE_MB}mb-$ROW_STYLE.psv"
echo "ledger  $(( $(aws s3api head-object --bucket "$OUT" --key "$LEDGER" --query ContentLength --output text) / 1024 / 1024 )) MB"

EXPECTED_REJECTED=$(( ROWS / 1000 ))
[ "$STATUS" = "PARTIALLY_SUCCEEDED" ] && [ "$READ" = "$ROWS" ] && [ "$REJECTED" = "$EXPECTED_REJECTED" ] \
  || { echo "FAIL: expected PARTIALLY_SUCCEEDED read=$ROWS rejected=$EXPECTED_REJECTED"; exit 1; }
echo "PASS"
