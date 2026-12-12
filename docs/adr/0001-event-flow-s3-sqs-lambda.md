# 0001 — Event flow S3 → SQS → Lambda

**Status:** Accepted

## Context
A file landing in S3 must trigger processing. Options: S3 invokes Lambda directly, or S3 publishes
to SQS and Lambda consumes the queue (event source mapping).

## Decision
S3 `ObjectCreated` (prefix `incoming/`, suffix `.csv`) → SQS `file-events` → Lambda via event source
mapping, `batch_size = 1`, `ReportBatchItemFailures` enabled. After `maxReceiveCount = 3` a message
moves to `file-events-dlq`.

## Consequences
- + Retries and a DLQ come for free; failed events can be inspected and replayed.
- + Back-pressure: a burst of uploads queues instead of throttling.
- + Visibility timeout must be ≥ 6× the Lambda timeout (AWS guidance) — enforced in OpenTofu.
- − One more resource to manage.
- S3 sends an `s3:TestEvent` message when the notification is configured; the handler must ignore it
  (observed in the Phase 1 spike).
- Delivery is at-least-once → idempotency is required (see FR8).
