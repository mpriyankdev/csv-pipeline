# 0005 — Reporting via DynamoDB job table + SNS event

**Status:** Accepted

## Decision
- DynamoDB table `file-jobs`, key `jobId` (= `bucket/key#etag`). Holds status, counts, timings,
  output locations, error. Created with a conditional put → also the idempotency guard.
- SNS topic `file-processing-results`, one message per file, with message attribute `status`
  so subscribers can filter. An SQS queue `results-audit` subscribes (stand-in for downstream systems).
- Logs/metrics in CloudWatch.

## Consequences
- "What happened to file X?" is one `GetItem`.
- New consumers subscribe to SNS without changing the Lambda.
