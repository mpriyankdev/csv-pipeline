#!/usr/bin/env bash
# Smoke test against the deployed stack on Floci (Phase 4: the full job lifecycle, ADR 0010).
#   1. the "mixed" golden input -> EXACTLY the golden ledger and rejected files, source archived and removed
#      from incoming/, job record PARTIALLY_SUCCEEDED 8/3/5, one result event in results-audit
#   2. the same bytes uploaded again -> skipped (FR8): no new attempt, no second event, removed from incoming/
#   3. a file with a broken header -> failed/ copy + .error.json, job FAILED, FAILED event
#   4. that failed file fires the files-failed alarm, and its ALARM notification reaches the ops-alerts queue
#      (metric -> alarm -> SNS -> subscriber; Phase 8, ADR 0015)
#   5. a message that is not an S3 notification lands in the DLQ within seconds, with its reason (ADR 0016)
#   6. the function's JVM logged full tiered JIT (level 4), not the C1-only Lambda default (ADR 0016)
#   and the DLQ is unchanged afterwards. Only the AWS CLI and coreutils are used (it runs in Jenkins too, Phase 7).
# Exit code 0 = pass.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export AWS_ACCESS_KEY_ID="${AWS_ACCESS_KEY_ID:-test}"
export AWS_SECRET_ACCESS_KEY="${AWS_SECRET_ACCESS_KEY:-test}"
export AWS_DEFAULT_REGION="${AWS_DEFAULT_REGION:-us-east-1}"
export AWS_ENDPOINT_URL="${AWS_ENDPOINT_URL:-http://localhost:4566}"
TIMEOUT="${TIMEOUT:-90}" # seconds; a cold start pulls the image and starts Spring
GOLDEN="$ROOT/app/src/test/resources/golden/mixed"

out() { tofu -chdir="$ROOT/infra/envs/local" output -raw "$1"; }
local_url() { echo "$AWS_ENDPOINT_URL/${1#*://*/}"; } # queue URLs use Floci's internal host name
IN="$(out inbound_bucket)"; OUT="$(out outbound_bucket)"; TABLE="$(out jobs_table)"
EVENTS="$(local_url "$(out file_events_queue_url)")"; DLQ="$(local_url "$(out file_events_dlq_url)")"
AUDIT="$(local_url "$(out results_audit_queue_url)")"
FUNCTION="$(out function_name)"; OPS="$(local_url "$(out ops_alerts_queue_url)")"; FAILED_ALARM="$FUNCTION-files-failed"
ALARM_TIMEOUT="${ALARM_TIMEOUT:-180}" # seconds; Floci evaluates alarms about once a minute
STARTED_AT="$(date -u +%Y-%m-%dT%H:%M:%S)" # alarm notifications older than this belong to earlier runs

RUN="smoke-$(date -u +%Y%m%d%H%M%S)"
SRC="incoming/smoke/$RUN/transactions.csv"
BAD="incoming/smoke/$RUN/broken.csv"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT

fail() { echo "FAIL: $*"; exit 1; }
ok() { echo "ok      $*"; }

dlq_count() { # visible + in flight: step 5 briefly hides messages that are not its own while it looks
  aws sqs get-queue-attributes --queue-url "$DLQ" \
    --attribute-names ApproximateNumberOfMessages ApproximateNumberOfMessagesNotVisible \
    --query '[Attributes.ApproximateNumberOfMessages, Attributes.ApproximateNumberOfMessagesNotVisible]' \
    --output text | tr -d '\r' | awk '{ print $1 + $2 }'
}
put() { # <local file> <key> -> job id (<bucket>/<key>#<etag>)
  local etag; etag="$(aws s3api put-object --bucket "$IN" --key "$2" --body "$1" --query ETag --output text)"
  echo "$IN/$2#${etag//\"/}"
}
exists() { aws s3api head-object --bucket "$1" --key "$2" >/dev/null 2>&1; }
job() { # <job id> <attribute> -> its value ("None" if absent)
  aws dynamodb get-item --table-name "$TABLE" --consistent-read --key "{\"jobId\":{\"S\":\"$1\"}}" \
    --query "Item.$2.*" --output text
}
wait_until_notified() { # <job id>: the job record is final and its event was published
  local start; start=$(date +%s)
  until [ "$(job "$1" notified)" = "True" ]; do
    (( $(date +%s) - start >= TIMEOUT )) && fail "job $1 not finished after ${TIMEOUT}s (status: $(job "$1" status))"
    sleep 1
  done
}
expect_job() { # <job id> <attribute> <expected>
  local actual; actual="$(job "$1" "$2")"
  [ "$actual" = "$3" ] || fail "job $2 is '$actual', expected '$3'"
}
same_as_golden() { # <bucket> <key> <golden file>
  aws s3 cp "s3://$1/$2" "$WORK/actual" --quiet
  cmp -s "$WORK/actual" "$3" || { echo "FAIL: s3://$1/$2 differs from $(basename "$3"):"; diff "$3" "$WORK/actual"; exit 1; }
  ok "s3://$1/$2 == $(basename "$3")"
}
find_key() { # <bucket> <prefix> <suffix> -> the single key under prefix ending in suffix
  aws s3api list-objects-v2 --bucket "$1" --prefix "$2" --query "Contents[?ends_with(Key, '$3')].Key | [0]" --output text
}
receive_batch() { # <queue url> -> up to 10 messages, one "<receipt handle><TAB><body>" line each
  # Up to 10 per call: these queues also hold messages from other runs (large-file tests, alarm OKs) that
  # nobody consumes. Taking one at a time, a few of those were enough to hide ours (Phase 9).
  aws sqs receive-message --queue-url "$1" --max-number-of-messages 10 --wait-time-seconds 1 \
    --visibility-timeout 5 --query 'Messages[].[ReceiptHandle,Body]' --output text | tr -d '\r' | grep -v '^None$' || true
}

take_event() { # <job id> -> status of this job's event in results-audit (consumed), or "" if none arrives
  local pattern='\"jobId\":\"'"$1"'\"' handle body
  for _ in $(seq 1 20); do
    while IFS=$'\t' read -r handle body; do
      [ -n "$handle" ] && grep -qF "$pattern" <<<"$body" || continue # someone else's: visible again in 5 s
      aws sqs delete-message --queue-url "$AUDIT" --receipt-handle "$handle"
      grep -o '"Value" *: *"[A-Z_]*"' <<<"$body" | head -1 | grep -o '[A-Z_]*"$' | tr -d '"'
      return
    done < <(receive_batch "$AUDIT")
  done
}

alarm_state() { aws cloudwatch describe-alarms --alarm-names "$FAILED_ALARM" --query 'MetricAlarms[0].StateValue' --output text; }
DLQ_BEFORE="$(dlq_count)"
ALARM_BEFORE="$(alarm_state)" # before step 3 uploads the broken file: did step 4 cause the transition?

echo "--- 1. golden file: s3://$IN/$SRC"
start=$(date +%s)
JOB="$(put "$GOLDEN/input.csv" "$SRC")"
wait_until_notified "$JOB"
echo "job finished after $(( $(date +%s) - start ))s: $JOB"
same_as_golden "$OUT" "processed/smoke/$RUN/transactions.psv" "$GOLDEN/expected.psv"
same_as_golden "$OUT" "rejected/smoke/$RUN/transactions.rejected.csv" "$GOLDEN/expected.rejected.csv"
ARCHIVED="$(find_key "$IN" archive/ "/smoke/$RUN/transactions.csv")"
[ "$ARCHIVED" != "None" ] || fail "no archive copy of $SRC"
same_as_golden "$IN" "$ARCHIVED" "$GOLDEN/input.csv"
exists "$IN" "$SRC" && fail "$SRC is still in incoming/"
ok "source removed from incoming/"
expect_job "$JOB" status PARTIALLY_SUCCEEDED
expect_job "$JOB" rowsRead 8; expect_job "$JOB" rowsValid 3; expect_job "$JOB" rowsRejected 5
expect_job "$JOB" attempt 1
ok "job record PARTIALLY_SUCCEEDED read=8 valid=3 rejected=5"
[ "$(take_event "$JOB")" = "PARTIALLY_SUCCEEDED" ] || fail "no PARTIALLY_SUCCEEDED event for $JOB in results-audit"
ok "result event in results-audit"

echo "--- 2. same bytes again (duplicate, FR8)"
[ "$(put "$GOLDEN/input.csv" "$SRC")" = "$JOB" ] || fail "identical upload got another job id"
start=$(date +%s)
while exists "$IN" "$SRC"; do
  (( $(date +%s) - start >= TIMEOUT )) && fail "duplicate upload not handled after ${TIMEOUT}s"
  sleep 1
done
expect_job "$JOB" attempt 1
[ -z "$(take_event "$JOB")" ] || fail "a second event was published for the duplicate"
ok "skipped: removed from incoming/, still attempt 1, no second event"

echo "--- 3. broken header (FR7): s3://$IN/$BAD"
printf 'transaction_id;amount\nTX-1;10.00\n' > "$WORK/broken.csv"
BAD_JOB="$(put "$WORK/broken.csv" "$BAD")"
wait_until_notified "$BAD_JOB"
expect_job "$BAD_JOB" status FAILED
FAILED_COPY="$(find_key "$IN" failed/ "/smoke/$RUN/broken.csv")"
ERROR_FILE="$(find_key "$IN" failed/ "/smoke/$RUN/broken.error.json")"
[ "$FAILED_COPY" != "None" ] && [ "$ERROR_FILE" != "None" ] || fail "failed/ copy or .error.json missing"
aws s3 cp "s3://$IN/$ERROR_FILE" "$WORK/error.json" --quiet
grep -q '"reason" *: *"invalid header' "$WORK/error.json" || { cat "$WORK/error.json"; fail "unexpected .error.json"; }
exists "$IN" "$BAD" && fail "$BAD is still in incoming/"
ok "failed/ copy + $(basename "$ERROR_FILE"): $(grep -o '"reason" *: *"[^"]*' "$WORK/error.json" | cut -c1-60)..."
[ "$(take_event "$BAD_JOB")" = "FAILED" ] || fail "no FAILED event for $BAD_JOB"
ok "FAILED event in results-audit"

take_alarm() { # -> "fresh" if an ALARM notification for FAILED_ALARM newer than this run arrives (consumed)
  local handle body changed
  for _ in $(seq 1 20); do
    while IFS=$'\t' read -r handle body; do
      [ -n "$handle" ] || continue
      # The alarm's JSON is a string inside the SNS envelope, so its quotes arrive escaped: \"AlarmName\":\"...\"
      grep -qF "\\\"AlarmName\\\":\\\"$FAILED_ALARM\\\"" <<<"$body" && grep -qF '\"NewStateValue\":\"ALARM\"' <<<"$body" || continue
      aws sqs delete-message --queue-url "$OPS" --receipt-handle "$handle" # ours, stale or fresh: consumed
      changed="$(grep -o '\\"StateChangeTime\\":\\"[0-9T:-]*' <<<"$body" | grep -o '[0-9][0-9T:-]*$')"
      [[ "$changed" > "$STARTED_AT" || "$changed" == "$STARTED_AT" ]] && { echo fresh; return; }
    done < <(receive_batch "$OPS")
  done
}

echo "--- 4. the failed file fires the alarm $FAILED_ALARM (up to ${ALARM_TIMEOUT}s)"
start=$(date +%s)
until [ "$(alarm_state)" = "ALARM" ]; do
  (( $(date +%s) - start >= ALARM_TIMEOUT )) && fail "$FAILED_ALARM still $(alarm_state) after ${ALARM_TIMEOUT}s"
  sleep 5
done
ok "$FAILED_ALARM is ALARM after $(( $(date +%s) - start ))s"
if [ "$ALARM_BEFORE" = "ALARM" ]; then
  # Still firing from a run less than a period ago: no new transition, so no new notification to look for.
  ok "it was already ALARM before this run: notification not re-checked"
else
  start=$(date +%s)
  until [ "$(take_alarm)" = "fresh" ]; do
    (( $(date +%s) - start >= 60 )) && fail "no ALARM notification for $FAILED_ALARM in ops-alerts"
  done
  ok "ALARM notification in ops-alerts"
fi

echo "--- 5. a poison message goes straight to the DLQ (ADR 0016), with its reason; consumed again"
POISON="$RUN poison: not an S3 notification"
aws sqs send-message --queue-url "$EVENTS" --message-body "$POISON" >/dev/null
start=$(date +%s); reason=""
until [ -n "$reason" ]; do
  (( $(date +%s) - start >= 60 )) && fail "poison message not in the DLQ after 60s (retried instead?)"
  while IFS=$'\t' read -r handle body reason_found; do
    [ "$body" = "$POISON" ] || continue # someone else's: visible again in 5 s
    aws sqs delete-message --queue-url "$DLQ" --receipt-handle "$handle"
    reason="$reason_found"
  done < <(aws sqs receive-message --queue-url "$DLQ" --max-number-of-messages 10 --wait-time-seconds 1 \
             --visibility-timeout 5 --message-attribute-names poisonReason \
             --query 'Messages[].[ReceiptHandle,Body,MessageAttributes.poisonReason.StringValue]' --output text \
           | tr -d '\r' | grep -v '^None$' || true)
done
ok "in the DLQ after $(( $(date +%s) - start ))s, reason: ${reason:0:60}"

echo "--- 6. the JVM runs with full tiered JIT, not the Lambda C1-only default (ADR 0016)"
# The newest log stream is the container that served this run; its first lines include the settings line.
STREAM="$(MSYS_NO_PATHCONV=1 aws logs describe-log-streams --log-group-name "/aws/lambda/$FUNCTION" \
  --order-by LastEventTime --descending --max-items 1 --query 'logStreams[0].logStreamName' --output text | tr -d '\r' | head -1)"
JVM="$(MSYS_NO_PATHCONV=1 aws logs get-log-events --log-group-name "/aws/lambda/$FUNCTION" --log-stream-name "$STREAM" \
  --start-from-head --limit 200 --query 'events[].message' --output text | tr -d '\r' | grep -o 'JVM settings: [^"]*' | head -1 || true)"
[ -n "$JVM" ] || fail "no 'JVM settings' line in log stream $STREAM"
grep -q 'JIT stops at level 4,' <<<"$JVM" || fail "unexpected JIT: $JVM"
ok "$JVM"

DLQ_AFTER="$(dlq_count)"
[ "$DLQ_AFTER" = "$DLQ_BEFORE" ] || fail "DLQ changed from $DLQ_BEFORE to $DLQ_AFTER messages"
echo "PASS"
