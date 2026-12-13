# 0012 — Infrastructure modules and security baseline

**Status:** Accepted (Phase 5, 2026-12-13)

## Context
Until Phase 4, `infra/envs/local/main.tf` was one flat file. NFR5 requires all infrastructure to be OpenTofu,
NFR7 the same modules on Floci and AWS, and NFR8 least privilege. Floci enforces **neither IAM nor resource
policies**: a plain-HTTP write to a TLS-only bucket succeeds there. A missing or excessive permission would
only show up on real AWS.

## Decisions

### Module boundaries: one module per responsibility, not per resource
| Module | Answers | Owns |
|---|---|---|
| `data-buckets` | Where do files live? | inbound and outbound buckets, multipart cleanup, security baseline |
| `file-event-queue` | How does an upload become work? | queue, DLQ, redrive-allow policy, queue policy, S3 notification |
| `job-reporting` | What happened to each file? | `file-jobs` table, results topic, `results-audit` queue and subscription |
| `converter-lambda` | Who does the work, with which rights? | function, role and policy, log group, event source mapping, job lease |

- Modules declare their providers but never configure them. Everything Floci-specific (endpoints,
  path-style S3, the endpoint as seen from inside the Lambda) is in `envs/local/main.tf`.
- `envs/aws` wires the same modules for a real account. It is **never applied** (there is no account), but
  it is validated and tested. Its difference from `envs/local` is visible in one diff: provider, backend,
  `force_destroy` and the Lambda's Floci endpoint.
- Rules that span modules are derived in one place, not repeated: the queue visibility timeout is
  6 × the Lambda timeout, and the job lease is the timeout + 30 s (inside `converter-lambda`).
- The refactor used `moved` blocks and planned as **0 add / 0 change / 0 destroy**. Without them the plan was
  18 add / 18 destroy, including the job table and its records. Behaviour changes came in a separate plan.

### Security baseline
| Resource | Baseline |
|---|---|
| Data buckets | SSE-S3 encryption; all four public-access blocks; ACLs disabled (`BucketOwnerEnforced`); a policy denying any request without TLS |
| State bucket | Same, plus versioning (old versions kept 90 days) and `prevent_destroy` |
| Queues | SQS-managed encryption at rest; the DLQ accepts only `file-events` (redrive-allow `byQueue`); only the inbound bucket may send to `file-events`, only the topic to `results-audit` |
| Job table | Deletion protection (off only in `local`); point-in-time recovery; encryption at rest (AWS-owned key) |
| Lambda | Actions exactly as reviewed; S3 limited to 5 prefixes; delete only on `incoming/`; no wildcard actions; no `"*"` resources; log retention 14 days |
| Concurrency | `maximum_concurrency = 10` on the **event source mapping**, not reserved concurrency: reserved concurrency throttles, and a throttled SQS message still counts as a receive, so a burst could send healthy files to the DLQ |

### Checked by `tofu test`, not by review
- Each module has `tests/*.tftest.hcl` with a **mocked AWS provider**. A test does a full apply in memory:
  nothing is created, and neither Floci nor AWS is needed. Both env roots have wiring tests for the
  cross-module rules: the visibility timeout is at least 6 × the timeout, the lease is longer than the
  timeout but shorter than the visibility timeout, 3 receives before the DLQ, and `latest` is never a
  valid tag.
- The IAM action list is asserted **exactly**: a new permission must change the test, which makes it a
  visible, reviewable decision.
- Mutation-checked: `sns:Publish` -> `sns:*` fails two assertions.
- Mocks need realistic ARNs (`mock_resource ... defaults = { arn = ... }`): the provider validates ARNs where
  they are consumed, and the mock's random strings are rejected.

## Deferred (with reasons)
- **KMS customer-managed keys** (S3, SQS, DynamoDB, and SNS, whose encryption *requires* KMS): key policies and
  rotation belong with a real account. The SNS topic is unencrypted until then; its events carry file names
  and counts, no transaction data. → Phase 10.
- **Versioning of the data buckets:** `archive/` and `failed/` already keep a copy per content. Versioning
  would also turn the ETag-conditional deletes (ADR 0010) into delete markers.
- **Third-party IaC scanning** (Trivy): Phase 6 CI.
- **Partner access to `incoming/`** (cross-account roles or SFTP): not specified yet.

## Consequences
- \+ Security rules live in tests: they fail the build, not a review.
- \+ The same modules run in two roots, so the claim "only environment configuration differs" (NFR7) is checked.
- − Two roots repeat the module wiring (about 50 lines). A wrapper module would remove that, at the cost of
  one more indirection and another state move. Revisit if a third environment appears.
- − `moved.tf` in `envs/local` can be deleted once no state with the old addresses exists (true now for
  local; kept one phase as documentation).
