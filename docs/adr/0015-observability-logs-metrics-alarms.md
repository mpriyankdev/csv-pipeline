# 0015 — Observability: structured logs, job metrics and operations alarms

**Status:** Accepted (Phase 8, 2026-12-14)

## Context
NFR4 asks for structured JSON logs with `jobId` correlation and the metrics `RowsProcessed`, `RowsRejected` and
`DurationMs`. Until Phase 8 the function logged plain text, logged every whole SQS event, and nobody would have
noticed a failed file or a full DLQ unless they looked. Constraints:
- The same code must run on Floci and AWS (NFR7).
- What we cannot see working on Floci, we cannot claim works.

## Decisions

### Logs: JSON (ECS) from the deployed function, with the file's context
- The function logs one JSON object per line, in Spring Boot's built-in ECS format. No extra library.
- **OpenTofu switches it on** (`LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`, asserted by `tofu test`). Tests and
  laptop runs keep readable plain text.
- **Per-file context** (MDC) is set while a file is processed: `jobId`, `objectKey`, `attempt`, and the SQS
  `messageId`, which tells retries of the same file apart. It is on every line, including the AWS adapters'.
  The context is removed on every exit, failures included: a warm Lambda reuses the thread, and the next file
  would otherwise be logged under the previous `jobId`.
- **`service.version`** comes from the jar manifest's `Implementation-Version`, i.e. the CI release. The code
  says which release wrote a line; no configuration can claim otherwise.
- ECS nests dotted names (`{"log":{"level":"INFO"}}`). Logs Insights flattens them again, so `log.level` works.
- `AWSLambdaUtils` logged every whole SQS event at INFO. It is now at WARN: noise, and it repeated file metadata.
- The one plain line per cold start (`FunctionClassUtils`) is written before Spring configures logging.

### Metrics: PutMetricData behind a port
- The `JobMetrics` port (`pipeline`) has a CloudWatch adapter (`aws`), with a contract test run against the fake
  and against Floci, like the other ports.
- Per finished file, one `PutMetricData` call into the namespace `AcmeBank/CsvConverter`:
  - `FilesProcessed`, `FilesFailed`, `RowsProcessed`, `RowsRejected` (Count)
  - `DurationMs` (Milliseconds, claim to completion of this attempt)
- **Zeros are sent too** (`FilesFailed = 0`). An alarm then sees "fine" instead of "missing data".
- **One dimension, `FunctionName`**, from `AWS_LAMBDA_FUNCTION_NAME`, which Lambda sets: deployments stay
  apart with no configuration. Nothing per file (key, `jobId`): every dimension value is a separate, billed
  series. Per-file detail lives in the logs and the job record.
- **Once per finished file, best effort:**
  - A duplicate delivery records nothing.
  - A failed `PutMetricData` is logged and **never** fails or retries a finished file.
  - So metrics are at most once, while result events stay at least once. The job table remains the truth.
- **IAM:** `PutMetricData` has no resource-level permissions, so AWS only accepts `Resource = "*"`.
  - The security baseline therefore has exactly one exception: that action, alone in its statement, with a
    `cloudwatch:namespace` condition.
  - The condition must equal the function's `METRICS_NAMESPACE`. One OpenTofu variable feeds both, and `tofu
    test` asserts it (mutation-checked: no condition, an extra action, another namespace).

**Why not EMF** (Embedded Metric Format, metrics as JSON log lines, the usual Lambda way, no API call or IAM):
Floci ignores it (tested). The metrics would never appear locally, and none of this phase's alarm checks could
run. PutMetricData costs one call per file (≈10–30 ms) and a narrowly scoped permission, and works identically
on both.

### Alarms: a fifth module, `operations-alarms`
- One SNS topic, `ops-alerts`. Every alarm notifies it on ALARM **and** on OK, so an alert is never left
  without its "resolved".
- Each alarm fires above 0 and treats missing data as fine:

| Alarm | Metric | Meaning |
|---|---|---|
| `<fn>-dlq-not-empty` | `AWS/SQS ApproximateNumberOfMessagesVisible` on the DLQ | files that failed 3 times |
| `<fn>-errors` | `AWS/Lambda Errors` | crash, timeout, OOM, broken start-up |
| `<fn>-files-failed` | `FilesFailed` (our metric) | a partner sent an unusable file |

- A bad *file* is not a Lambda error: the handler reports it per message, so it shows up as retries, then the DLQ.
- **Subscribers are chosen per environment; the module owns them**, so the env roots stay wiring only (ADR 0012):
  - local: SQS queue `ops-alerts`, 60 s periods (the smoke test reads the queue)
  - aws: `alert_emails` from an `*.auto.tfvars` file. That pattern is git-ignored, so no address reaches the
    public repo; a plain `*.tfvars` would be committed.
- The topic is unencrypted, with the same documented Trivy exception and expiry as the results topic
  (ADR 0012: SNS encryption needs KMS). Notifications carry alarm names and counts only.
- Period: 300 s by default (AWS/SQS metrics arrive every 5 minutes on AWS), 60 s on Floci.

### What Floci can and cannot prove
| Proven on Floci | Only by `tofu test` |
|---|---|
| JSON logs with all fields, from the real function | Lambda errors alarm (Floci produces no `AWS/Lambda` metrics) |
| Metrics arrive with the right sums and units (the SDK's CBOR protocol works) | IAM: Floci enforces no policies |
| Alarms evaluate within about a minute and notify SNS → SQS | Email subscriptions |
| DLQ alarm fires and clears; DLQ redrive (`start-message-move-task`) | |

The smoke test gained step 4: the deliberately broken file must fire `files-failed`, and an ALARM notification
newer than the run must reach `ops-alerts`. Mutation-checked: with the alarm's actions disabled, it fails.

## Consequences
- \+ One file can be followed through the logs (`filter jobId = …`), and every line names its release.
- \+ Someone is told when files fail, when the DLQ fills, or when the function breaks, with a runbook entry each.
- − A deployment takes up to about a minute longer (step 4 waits for the alarm).
- − **A rollback to a release older than Phase 8 slice 3 removes the alarms** (CD applies that release's own
  infrastructure, ADR 0014) until a newer release is deployed again.
- − A metric can be lost: a kill right before recording, or a failed `PutMetricData`. Counts in CloudWatch are
  a lower bound; the job table is exact.
- Tests: a second `@SpringBootTest` with other logging properties does **not** reconfigure Logback (it is set
  up once per JVM by the first cached context), so such a test passes or fails depending on test order. The
  JSON format is tested on Spring Boot's own encoder, on a private Logback context.
