# 0010 — Job lifecycle and idempotency

**Status:** Accepted (Phase 4, 2026-12-13)

## Context
SQS delivers **at least once**, S3 can send an event twice, a partner can upload the same file again or
overwrite it with a corrected one, and a Lambda can die at any line (timeout, out of memory). FR5–FR9 and
NFR2 still require one job record, one result event and no duplicate or stale outputs per file.
Exactly-once *delivery* does not exist; exactly-once *effect* does, if every step is designed for repetition.

## Decisions

### Job identity
`jobId = <bucket>/<key>#<etag>` (ADR 0005). Same key and same bytes is the same job (a redelivery or an
identical re-upload); a corrected file under the same name has another ETag and is a new job.

### The lifecycle (`FileJobProcessor`)
| # | Step | If we die after this step, the redelivery... |
|---|---|---|
| 1 | **Claim**: DynamoDB conditional write; new item `IN_PROGRESS`, `attempt=1`, `leaseUntil=now+lease` | waits for the lease, then takes over |
| 2 | **Convert**: GetObject with `If-Match: etag`, stream through the converter into uploads that are not yet visible | redoes the job (nothing visible yet) |
| 3 | **File**: copy the source to `archive/` (or `failed/`) with `x-amz-copy-source-if-match`, then commit the outputs and write `.error.json` | redoes the job and writes the same bytes to the same keys |
| 4 | **Complete**: final status, counts and outputs, conditional on `attempt = mine` | only finishes steps 5–6 |
| 5 | **Notify**: SNS publish, then `notified=true` | publishes again if `notified` is still false |
| 6 | **Clean up**: delete the source from `incoming/` with `If-Match: etag` | nothing left to do |

- **Claim results:** `Claimed(attempt)`, `AlreadyFinal(record)` (duplicate: finish steps 5–6 only) or
  `InProgressElsewhere` (the message is returned as failed and retried after the visibility timeout, which is
  longer than the lease).
- **Lease** = Lambda timeout + 30 s (90 s), computed by OpenTofu (`JOB_LEASE_SECONDS`). A crashed attempt
  never blocks a file forever. An attempt that fails with an *exception* releases its lease at once.
- **Fencing:** `complete` succeeds only for the current `attempt`. A slow "zombie" attempt whose lease was
  taken over stops there without notifying or deleting anything. Its earlier writes were identical, because
  steps 2–3 are deterministic.
- **Every operation on the partner's source is ETag-conditional.** A file overwritten before or during
  processing ends as `SUPERSEDED`; its outputs are aborted (the conditional copy is the last check before
  anything becomes visible). A newer upload under the same key is never deleted.
- **Status values:** `IN_PROGRESS`, `SUCCEEDED`, `PARTIALLY_SUCCEEDED`, `FAILED`, `SUPERSEDED`.

### Keys
- `processed/<path>/<name>.psv` and `rejected/<path>/<name>.rejected.csv` keep the plain name: the latest
  version is where downstream expects it.
- `archive/<date>/<etag>/<path>/<name>.csv` and `failed/<date>/<etag>/<path>/<name>.csv` (+ `<name>.error.json`)
  are unique per content, so a later file with the same name never overwrites the audit copy. `<date>` is
  the S3 event's `eventTime` (UTC). It is the same on every redelivery, so a retry after midnight writes the
  same key.

### Events
- One event per finished job (FR6), including `FAILED` and `SUPERSEDED`. A skipped duplicate gets **no** event.
- Delivery is at least once: a death between publish and `notified=true` publishes again. Consumers
  deduplicate on `jobId`. The event JSON has a `schemaVersion` and is pinned by a unit test.

### Reprocessing the same bytes (decided 2026-12-13: option A)
A runbook procedure, not a feature: delete the job's DynamoDB item, then copy the file from `archive/` or
`failed/` back to `incoming/`. Rejected: a "reprocess" upload flag, which would let any uploader bypass the
duplicate protection. A replay script can be added in Phase 10 if operations wants one.

### Testing approach
- The lifecycle depends on three ports: `JobStore`, `ObjectStore` and `ResultPublisher`. ArchUnit enforces
  that only the `aws` package uses the AWS SDK.
- Each port has a **contract test** that runs against an in-memory fake (unit test) and against the real
  adapter on Floci (Testcontainers integration test). The lifecycle tests use the fakes, so they are
  fast and still trustworthy.
- Fault injection (dynamic proxies) checks a failure *and* a hard kill before every step: after
  redelivery, the end state equals a clean run.

## Consequences
- \+ "What happened to file X?" is one `GetItem`. Duplicates and crashes are handled by design, not by luck.
- − Retention: job records have no TTL yet (revisit in Phase 10).
- − If v2 of a file has no rejected rows, v1's `rejected/<name>.rejected.csv` stays. Consumers should use the
  `outputs` in the event or job record, not guess keys.
- − A small window remains between the conditional copy and the output commit (milliseconds): an overwrite
  exactly then can let v1's ledger land after v2's. It is acceptable here; a per-key sequence check would
  close it.
- Lesson learned: the fake and the real upload differed when a library closed the stream (Jackson
  auto-closes). The contract now pins "closing `stream()` never discards the upload".
