# Architecture

The system on one page, for someone taking it over. Each section points to the ADR that decided it; the
runbook has the commands. Requirements: [requirements.md](requirements.md). What proves each one:
[traceability.md](traceability.md).

## 1. Context
Partner payment processors drop a daily transactions CSV into S3. The bank's legacy ledger only reads
pipe-delimited files. The converter turns each file into a ledger file plus a file of rejected rows, records
the outcome, and tells downstream systems and operators.

```mermaid
flowchart LR
    partner([Partner processor]) -- "CSV file" --> inbound[(S3 inbound<br/>incoming/)]
    inbound --> conv[[csv-converter]]
    conv -- ".psv + .rejected.csv" --> outbound[(S3 outbound)]
    outbound --> ledger([Core-banking ledger])
    conv -- "one event per file" --> downstream([Downstream systems])
    conv -- "alarms" --> ops([Operations])
```

## 2. Components (AWS)
```mermaid
flowchart LR
    s3in[(S3 inbound<br/>incoming/*.csv)] -- "ObjectCreated" --> q[SQS file-events]
    q -- "batch 1, partial failures" --> fn[Lambda csv-converter<br/>container image, Java 25]
    q -- "3 failed receives" --> dlq[SQS file-events-dlq]
    fn -- "poison message, at once" --> dlq
    fn --> s3out[(S3 outbound<br/>processed/ rejected/)]
    fn -- "archive/ or failed/" --> s3in
    fn --> ddb[(DynamoDB file-jobs)]
    fn --> sns[SNS file-processing-results]
    fn --> cw[CloudWatch metrics<br/>AcmeBank/CsvConverter]
    cw --> alarms{{alarms}}
    dlq --> alarms
    alarms --> ops[SNS ops-alerts]
```

| Component | Role | ADR |
|---|---|---|
| S3 inbound | `incoming/` receives files; `archive/` and `failed/` keep processed sources | 0001, 0010 |
| SQS `file-events` + DLQ | buffers notifications, retries, bounds concurrency (max 10); DLQ after 3 receives, 14 days | 0001 |
| Lambda `csv-converter` | container image on `lambda/java:25`, 2048 MB / 180 s, one file per invocation | 0002, 0008, 0016 |
| S3 outbound | `processed/<path>.psv`, `rejected/<path>.rejected.csv`, written by streaming multipart upload | 0009, 0011 |
| DynamoDB `file-jobs` | one item per file version (`<bucket>/<key>#<etag>`): claim, lease, status, counts | 0005, 0010 |
| SNS `file-processing-results` | one result event per file (a local SQS `results-audit` subscribes) | 0005 |
| CloudWatch | JSON logs; 5 job metrics; alarms DLQ-not-empty, Lambda errors, files-failed -> `ops-alerts` | 0015 |

Floci emulates all of it locally. `infra/envs/local` and `infra/envs/aws` use the same four-plus-one modules
(`data-buckets`, `file-event-queue`, `converter-lambda`, `job-reporting`, `operations-alarms`); only the
environment folders differ (ADR 0012).

## 3. Inside the function
```mermaid
flowchart TB
    subgraph root ["com.acmebank.csvconverter"]
        handler["ProcessFileEvents<br/>(SQS batch -> files)"]
    end
    subgraph s3pkg ["s3"]
        parser["S3EventParser"]
    end
    subgraph pipeline ["pipeline (lifecycle + ports)"]
        proc["FileJobProcessor"]
        ports["ports: JobStore, ObjectStore,<br/>ResultPublisher, JobMetrics, DeadLetters"]
    end
    subgraph domain ["domain (pure Java)"]
        conv["TransactionFileConverter<br/>RowValidator, PsvWriter,<br/>DuplicateIdDetector"]
    end
    subgraph aws ["aws (only package with the AWS SDK)"]
        adapters["DynamoDbJobStore, S3ObjectStore,<br/>SnsResultPublisher, CloudWatchJobMetrics,<br/>SqsDeadLetters"]
    end
    handler --> parser
    handler --> proc
    proc --> conv
    proc --> ports
    adapters -. implements .-> ports
```
- **Ports and adapters.** The lifecycle (`pipeline`) talks to AWS only through ports; adapters live in `aws`.
  Each port has one **contract test** run against the in-memory fake and against Floci, so the fake cannot
  drift from the real thing.
- **Rules as tests** (`ArchitectureTest`): `domain` depends only on the JDK and FastCSV; only `aws` uses the AWS
  SDK; `pipeline` does not depend on the adapters; `domain` knows nothing of the Lambda wiring.
- `domain` holds the conversion (ADR 0009): FastCSV, strict UTF-8, header in any order, rows streamed one by
  one; memory only grows with the duplicate-id table (64-bit hashes, ~256 MB for 17.6 M rows, ADR 0016).
- Spring Boot / Spring Cloud Function only wires things (`AwsConfig`, `PipelineConfig`).

## 4. The life of one file (ADR 0010)
```mermaid
sequenceDiagram
    participant Q as SQS
    participant F as csv-converter
    participant J as file-jobs
    participant In as S3 inbound
    participant Out as S3 outbound
    participant T as SNS
    Q->>F: notification (key, ETag)
    F->>J: claim (conditional put, lease = timeout + 30 s)
    F->>In: read (if ETag still matches)
    F->>Out: stream .psv and .rejected.csv (multipart, not yet completed)
    F->>In: conditional copy to archive/ (or failed/ + .error.json)
    F->>Out: complete the uploads (commit)
    F->>J: complete (fenced by attempt)
    F->>T: result event
    F->>In: conditional delete from incoming/
```
- Every step is idempotent and fenced: a redelivery, a crash at any step, or a second instance ends in the same
  state (tested for every step). The same bytes again are skipped (FR8); a corrected file under the same name
  is a new job (new ETag).
- A row that fails validation is a business outcome (rejected file), and a file without one valid row is
  FAILED: neither is retried. Only *errors* are retried (3 times, then the DLQ). A message that is not even a
  readable S3 notification goes to the DLQ at once (ADR 0016).

## 5. Delivery
```mermaid
flowchart LR
    dev([git push main]) --> gh[GitHub]
    gh -- "polled every 2 min" --> ci[Jenkins CI<br/>Jenkinsfile]
    ci -- "jar + lib zip, 0.1.N" --> art[(Artifactory<br/>libs-release-local)]
    ci -- "fresh publish only" --> cd[Jenkins CD<br/>Jenkinsfile.cd]
    art --> cd
    cd -- "image, Trivy gate" --> ecr[(ECR)]
    cd -- "tofu apply" --> env[Floci environment]
    cd -- "smoke test fails" --> rb[rollback to previous release]
```
- **CI** (ADR 0013): build + unit tests + JaCoCo, integration tests on Floci (Testcontainers), `tofu test` and
  validation (`scripts/check-infra.sh`), Trivy (`scripts/security-scan.sh`); then `main` publishes
  `0.1.<commit count>` once (`scripts/publish-artifact.sh`). Maven only through Artifactory.
- **CD** (ADR 0014, `scripts/deploy-release.sh`): the image is built from the published jar (never rebuilt from
  source), scanned, pushed, deployed with that release's own infrastructure, and smoke-tested
  (`scripts/smoke-local.sh`, 6 steps). A failed smoke test rolls back to the previous release automatically.
- **Traceability** (NFR6): image tag `<git-sha>-<utc>`, Lambda tags `app.version` / `app.git-sha`, artifact
  properties `git.sha` / `build.url`, and `service.version` on every log line.

## 6. Where each decision lives
| Topic | ADR |
|---|---|
| Event flow, why SQS between S3 and Lambda | [0001](adr/0001-event-flow-s3-sqs-lambda.md) |
| Container image, Java 25 / Spring Boot 4 | [0002](adr/0002-lambda-as-container-image.md), [0003](adr/0003-java25-spring-boot-4.md) |
| Bad rows, CSV rules, output formats | [0004](adr/0004-bad-rows-skip-and-reject-file.md), [0009](adr/0009-csv-parsing-validation-and-output-formats.md) |
| Reporting (DynamoDB + SNS) | [0005](adr/0005-reporting-dynamodb-and-sns.md) |
| Artifact flow, packaging, image tags | [0006](adr/0006-artifact-flow-jar-in-artifactory-image-in-ecr.md), [0008](adr/0008-lambda-packaging-and-image-tags.md) |
| Remote state, modules, security baseline | [0007](adr/0007-opentofu-remote-state-on-floci.md), [0012](adr/0012-infrastructure-modules-and-security-baseline.md) |
| Job lifecycle, idempotency, streaming | [0010](adr/0010-job-lifecycle-and-idempotency.md), [0011](adr/0011-streaming-multipart-upload.md) |
| CI, CD | [0013](adr/0013-ci-pipeline.md), [0014](adr/0014-cd-pipeline.md) |
| Logs, metrics, alarms | [0015](adr/0015-observability-logs-metrics-alarms.md) |
| 1 GB sizing, poison messages, JVM, base image | [0016](adr/0016-hardening-large-files-poison-messages-jvm.md) |
