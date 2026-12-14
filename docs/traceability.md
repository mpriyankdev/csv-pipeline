# Requirements traceability

Each requirement of [requirements.md](requirements.md): where it is implemented, and what proves it.
"Smoke n" is step n of `scripts/smoke-local.sh`, which CD runs against every deployed release. Test classes are
under `app/src/test/java/com/acmebank/csvconverter/`; `tofu test` runs under `infra/**/tests/`.
**Gaps** are listed honestly at the end of each table: proven only by hand, or not at all.

## Functional requirements
| Id | Implemented in | Proven by |
|---|---|---|
| FR1 trigger | `file-event-queue` module (S3 notification, `incoming/`, `.csv`), `ProcessFileEvents` | Smoke 1; `ProcessFileEventsTest`; `FileJobProcessorTest.objectsOutsideIncomingAreIgnored`; tofu `only_the_bucket_may_send` |
| FR2 valid rows -> `.psv` | `domain/TransactionFileConverter`, `PsvWriter`, `pipeline/OutputKeys` | `GoldenFileTest` (golden files in `app/src/test/resources/golden/`); smoke 1 compares the deployed output with the same golden files |
| FR3 escaping | `domain/PsvWriter` | `PsvWriterTest.escapesPerFr3`; golden files |
| FR4 rejected rows + reasons | `domain/TransactionFileConverter`, `RowValidator` | `RowValidatorTest` (46 cases); `TransactionFileConverterTest.lineNumbersAreThoseOfTheRecordStartAcrossMultiLineFields`; golden files; smoke 1 |
| FR5 job record | `pipeline/FileJobProcessor`, `aws/DynamoDbJobStore` | `JobStoreContract` (fake + Floci); smoke 1 (PARTIALLY_SUCCEEDED 8/3/5), smoke 3 (FAILED) |
| FR6 result event | `aws/SnsResultPublisher` | `SnsResultPublisherTest`, `SnsResultPublisherIT`; smoke 1 and 3 read it from `results-audit`; tofu `events_reach_the_audit_queue` |
| FR7 unprocessable file -> `failed/` | `pipeline/FileJobProcessor`, `OutputKeys` | `FileJobProcessorTest.unprocessableFileMovesToFailedWithAnErrorFile`; `TransactionFileConverterTest` (empty, header only, invalid header, unclosed quote, invalid UTF-8); smoke 3 |
| FR8 idempotency | claim / lease / fencing (ADR 0010) | `FileJobProcessorTest.duplicateDeliveryIsNotProcessedAgain`, `identicalReUploadIsSkippedAndRemovedFromIncoming`, `correctedFileUnderTheSameNameIsANewJob`; `FileJobProcessorIT.goldenFileEndToEndThenDuplicateIsSkipped`; smoke 2 |
| FR9 archive the source | `pipeline/FileJobProcessor` (conditional copy + delete) | `FileJobProcessorTest.partiallyValidFileIsConvertedArchivedRecordedAndAnnounced`; smoke 1 |

## Non-functional requirements
| Id | Implemented in | Proven by |
|---|---|---|
| NFR1 1 GB, flat memory | streaming parse + multipart upload (ADR 0011); duplicate table at 3/4; 2048 MB / 180 s; full tiered JIT (ADR 0016) | `FileJobProcessorIT.largeFileStreamsThroughMultipartUpload`; `DuplicateIdDetectorTest`; tofu `sized_for_one_gigabyte_files`; smoke 6 (JIT level). **Gap:** the 1 GB run itself (`scripts/large-file-local.sh`) is manual, not in CI/CD (a ~2 GB upload per build) |
| NFR2 at-least-once, no duplicates | lifecycle (ADR 0010) | `FileJobProcessorTest.redeliveryAfterAFailureAtAnyStepEndsInTheSameState` (a crash at every step), `zombieAttemptStopsAfterATakeover`, `overwriteDuringConversionAbortsTheStaleOutputs`; tofu `timeouts_lease_and_retries_fit_together` |
| NFR3 retries, DLQ, replay | `file-event-queue` (3 receives, DLQ 14 days); poison messages via `DeadLetters` (ADR 0016) | tofu `dead_letter_setup`; `ProcessFileEventsTest`; `DeadLettersContract` (fake + Floci); smoke 5. **Gap:** replay (DLQ redrive) was tested by hand once (runbook, Phase 4 section), not automated |
| NFR4 JSON logs, metrics | ECS logs via env (tofu), MDC; `JobMetrics` -> PutMetricData (ADR 0015) | `StructuredLoggingTest`; `FileJobProcessorTest.everyLineAboutAFileCarriesItsJobIdObjectKeyAndAttempt`; `JobMetricsContract` (fake + Floci); tofu `logs_are_structured_json`; smoke 4 (metric -> alarm -> notification) |
| NFR5 100 % OpenTofu | `infra/` (bootstrap, 5 modules, 2 environments) | CI runs `scripts/check-infra.sh` (fmt, validate, `tofu test`); destroy and rebuild from scratch verified in Phase 5. **Gap:** no drift detection (a manual console change would go unnoticed until the next apply) |
| NFR6 traceability | image tag `<sha>-<utc>`, Lambda tags, artifact properties, `service.version` in logs | tofu `the_function_records_its_release`, `an_unknown_release_is_marked_as_such`, `latest_is_never_a_valid_tag`; `publish-artifact.sh` refuses to republish a version from another commit; CD build descriptions |
| NFR7 same code on Floci and AWS | modules shared; only `envs/local` holds Floci settings (ADR 0012) | tofu `aws_has_no_floci_settings_and_full_protection`, `local_specifics`; `envs/aws` validated in CI. **Gap:** `envs/aws` has never been applied to a real AWS account |
| NFR8 least privilege | one IAM policy in `converter-lambda` | tofu `iam_policy_is_least_privilege` (exact action list, resources per statement, DLQ-only `sqs:SendMessage`, namespace condition on `PutMetricData`). **Gap:** Floci enforces no IAM; only real AWS would prove that nothing *needed* is missing |

## Architecture rules
| Rule | Proven by |
|---|---|
| `domain` uses only the JDK and FastCSV; only `aws` uses the AWS SDK; `pipeline` does not depend on adapters | `ArchitectureTest` |
| `domain` line and branch coverage >= 90 % | JaCoCo check in `mvn verify` (CI gate) |
| No fixable CRITICAL vulnerability reaches ECR | Trivy gate in `scripts/deploy-release.sh` (HIGH -> UNSTABLE) |
| Every change to the infrastructure security baseline is deliberate | `tofu test` security runs per module (ADR 0012) |
