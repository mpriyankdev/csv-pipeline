# Handover

For whoever takes this over: how to work on it, what it would take to run it on real AWS, and what is not
done. Read first: [README](../README.md) → [architecture.md](architecture.md) → [requirements.md](requirements.md)
→ [traceability.md](traceability.md) → the ADRs when a decision surprises you → [runbook.md](runbook.md) to operate.

## State at handover (2026-12-14)
- All requirements implemented; release `0.1.34` deployed on Floci by CD (UNSTABLE: base image findings, below).
- `main` on GitHub is the only branch that publishes. Every push to `main` builds, publishes `0.1.<commit count>`,
  deploys and smoke-tests it, and rolls back automatically if the smoke test fails.

## Making a change
1. **Start the platform** (runbook, Phase 1) and check health. Everything runs locally; there is no shared env.
2. **Write the test first.** Where it goes depends on the layer:

   | Change | Test |
   |---|---|
   | validation, CSV or output format | `domain/*Test`; output format changes need the golden files updated on purpose (`app/src/test/resources/golden/`) |
   | lifecycle (claim, retries, outputs) | `pipeline/FileJobProcessorTest` with the in-memory fakes, including the crash-at-every-step test |
   | an AWS adapter | the port's `*Contract` (runs against the fake **and** Floci): change the contract, not only the adapter |
   | infrastructure | a `tofu test` run in the module or environment; IAM changes must change `iam_policy_is_least_privilege` |
   | something only a deployment shows | a step in `scripts/smoke-local.sh` (CD runs it on every release) |
3. **Run locally:** `cd app && ./mvnw verify` (needs Docker for the Floci ITs; `-DskipITs` without),
   `scripts/check-infra.sh`, then `scripts/deploy-local.sh && scripts/smoke-local.sh`.
4. **Check that the test can fail**: break the code once and watch it go red. In this project that check found
   weak checks more than once, e.g. a smoke step that read the alarm state too late (mutation checks: ADRs 0013–0016).
5. **Decisions** get an ADR in `docs/adr/` (and a line in its README); operating knowledge goes to the runbook.
6. **Push to `main`.** Watch CI (`csv-pipeline/main`) and CD (`csv-pipeline-cd`) in Jenkins. To try pipeline
   changes before pushing, use a throwaway job and a scratch clone (CLAUDE.md, "Test pipeline changes").

Rules that are easy to break (each one has bitten this project; CLAUDE.md lists the full set):
- Only `aws` may use the AWS SDK (ArchUnit); a new AWS call needs a port, an adapter and a contract test.
- Old releases must stay deployable: new tofu variables need defaults or come as `TF_VAR_*` (ADR 0014).
- Renaming or moving tofu resources needs `moved` blocks; destroying state is never the fix.
- Never commit secrets: they live in `platform/.env` and `*.auto.tfvars` (both git-ignored).

## Going to real AWS
`infra/envs/aws` is validated and tested in every CI build but has **never been applied**. The full plan, with the
decisions it needs, is in [aws-rollout-plan.md](aws-rollout-plan.md). In short, before the first apply:
1. **Account and access:** a deployment role for CD (not personal keys); decide the region (`var.region`).
2. **Bootstrap:** `infra/bootstrap` with `-var env=dev` and no `aws_endpoint` creates the state bucket
   (`dev-acme-tfstate`) and the ECR repository; `envs/aws/backend.tf` already points at that bucket.
3. **KMS:** buckets use SSE-S3 and the SNS topics are unencrypted, accepted only "until there is a real account"
   (ADR 0012, Trivy exceptions expiring 2027-06-30). Decide on customer-managed keys first.
4. **Alerts:** set `alert_emails` in `infra/envs/aws/alerts.auto.tfvars`; each address confirms once.
5. **CD:** `scripts/deploy-release.sh` deploys to `envs/local`. A real environment needs its own stage with the
   AWS endpoint, credentials and an approval step; the smoke test needs the AWS queue URLs.
6. **First run on AWS should check what Floci cannot:** IAM (Floci enforces none; a missing permission shows up
   only there), the Lambda errors alarm (Floci has no `AWS/Lambda` metrics), the timeout, the real cold start and
   the 1 GB duration at 2048 MB (estimated 40–60 s; ADR 0016), and that the JVM settings line says level 4.

## Known limitations and risks
| What | Impact | Where |
|---|---|---|
| CD is always UNSTABLE: 30 fixable HIGH in the AWS base image's OS packages | none in our code; noise that can hide a new finding | runbook "Base image check"; ADR 0016 |
| JIT setting relies on an undocumented bootstrap detail | a new base image could silently bring back C1-only (2.5x slower large files) | smoke 6 catches it; ADR 0016 |
| 1 GB run not automated | a regression in memory or speed is only found by running `large-file-local.sh` | traceability NFR1 |
| DLQ replay tested by hand only | the procedure could rot | runbook, Phase 4 section |
| Metrics are best effort | CloudWatch counts are a lower bound; the job table is exact | ADR 0015 |
| A file larger than ~1 GB of narrow rows | the duplicate table's next doubling (2^26) would not fit the heap | ADR 0016; raise memory first |
| No drift detection | a console change on AWS goes unnoticed until the next apply | traceability NFR5 |
| Floci differs from AWS | no IAM, no timeout enforcement, no `AWS/Lambda` metrics, no init type (set by hand) | CLAUDE.md gotchas |

## Backlog (not started)
- A scheduled Jenkins job for `ROW_STYLE=narrow scripts/large-file-local.sh 1024` (nightly, not per build).
- Automate the DLQ redrive check (a poison message is deleted, a failed file is redriven and finishes).
- Real AWS environment and its CD stage (section above); `tofu plan` drift check on a schedule.
- Customer-managed KMS keys for buckets and topics.
- Bump the base image digest once AWS ships the OS fixes (runbook "Base image check").

## Manual items (no automation by design)
- Artifactory users and permissions: UI only in the OSS edition (runbook, Phase 1).
- Cleanup an admin can do in the Artifactory UI: test releases `0.0.21`, `0.0.24`, `0.0.25` (0.0.25 is
  deliberately broken) and the `_permission-check/` folders in the `libs-*` repositories.
- Releases are never deleted otherwise: rollback depends on them (ADR 0014).
