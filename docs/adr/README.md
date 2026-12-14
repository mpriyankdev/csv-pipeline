# Architecture Decision Records

An ADR records one significant decision: the context, the decision, and its consequences.
They are immutable — if a decision changes, write a new ADR that supersedes the old one.

| # | Title | Status |
|---|---|---|
| [0001](0001-event-flow-s3-sqs-lambda.md) | Event flow S3 → SQS → Lambda | Accepted |
| [0002](0002-lambda-as-container-image.md) | Lambda packaged as a container image | Accepted (Floci note corrected 2026-12-13) |
| [0003](0003-java25-spring-boot-4.md) | Java 25 + Spring Boot 4.2 + Spring Cloud Function | Accepted |
| [0004](0004-bad-rows-skip-and-reject-file.md) | Invalid rows are skipped and written to a rejected file | Accepted |
| [0005](0005-reporting-dynamodb-and-sns.md) | Reporting via DynamoDB job table + SNS event | Accepted |
| [0006](0006-artifact-flow-jar-in-artifactory-image-in-ecr.md) | Jar in Artifactory, image built at deploy time into ECR | Accepted |
| [0007](0007-opentofu-remote-state-on-floci.md) | OpenTofu remote state in S3 (on Floci locally) | Accepted |
| [0008](0008-lambda-packaging-and-image-tags.md) | Lambda packaging: thin jar + lib, pinned base image, unique image tags | Accepted |
| [0009](0009-csv-parsing-validation-and-output-formats.md) | CSV parsing, validation rules and output formats | Accepted |
| [0010](0010-job-lifecycle-and-idempotency.md) | Job lifecycle and idempotency (claim, lease, fencing, ETag conditions) | Accepted |
| [0011](0011-streaming-multipart-upload.md) | Streaming outputs with S3 multipart upload | Accepted |
| [0012](0012-infrastructure-modules-and-security-baseline.md) | Infrastructure modules and security baseline (tofu tests) | Accepted |
| [0013](0013-ci-pipeline.md) | CI pipeline: gates, versioning and publishing | Accepted |
| [0014](0014-cd-pipeline.md) | CD pipeline: deploying releases, image gate and rollback | Accepted |
| [0015](0015-observability-logs-metrics-alarms.md) | Observability: structured logs, job metrics and operations alarms | Accepted |
| [0016](0016-hardening-large-files-poison-messages-jvm.md) | Hardening: 1 GB files, poison messages, JVM settings, base image | Accepted |
