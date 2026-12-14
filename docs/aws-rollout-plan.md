# Plan: running csv-converter on real AWS

**Status:** ready to follow; nothing done yet (written 2026-12-15 against release `0.1.36`).

How to use it: fill in the worksheet once, do Part A (repository, no AWS needed) whenever convenient, then
Parts B → E in order on the day. Every step says how you know it worked. Commands use bash (Git Bash on Windows)
from the repository root; `<…>` are worksheet values.

## Worksheet (decide once, write the answers here or in an ADR)
| Key | Question | Recommendation | Your value |
|---|---|---|---|
| `ACCOUNT_ID` | Which AWS account for `dev`? | a new account used only for this, in an AWS Organization; `prod` gets another one later | |
| `REGION` | Where may transaction data live? | an EU region (e.g. `eu-central-1`) for an EU bank; compliance decides | |
| `ADMIN_PROFILE` | AWS CLI profile of your admin login | IAM Identity Center (`aws configure sso`), not access keys | |
| `ALERT_EMAILS` | Who gets alarms? | a team mailbox | |
| `KMS` | Customer-managed keys? | yes (one key per environment) | |
| `RETENTION` | Keep `archive/`, `failed/`, `processed/`, `rejected/` how long? | ask compliance; until then: 400 days, then delete | |
| `PARTNERS` | How do partners deliver files? | a role per partner, write-only to `incoming/<partner>/` (or AWS Transfer Family if they need SFTP) | |
| `CONSUMERS` | Who reads the result events? | their accounts subscribe to the SNS topic | |

Fixed by this plan (no decision needed): environment name `dev`; bucket names get the account id (S3 names are
global); CD keeps running on the local Jenkins and uses a deploy role with short-lived credentials.

## Part A — repository changes (no AWS account needed; test each on Floci / with `tofu test`)
Work in slices as in Phases 1–10: test first, mutation check, commit. Floci must keep working after every slice
(`scripts/deploy-local.sh && scripts/smoke-local.sh`), and old releases must stay deployable (ADR 0014).

### A1. Names, region and backend from the account (small)
- `infra/envs/aws`: add `data "aws_caller_identity" "current" {}`; bucket names
  `"${var.env}-acme-txn-inbound-${data.aws_caller_identity.current.account_id}"` (same for outbound).
  `envs/local` keeps `local-acme-txn-*` unchanged.
- `infra/envs/aws/backend.tf`: remove `bucket` and `region` (partial configuration); they are passed at init:
  `-backend-config="bucket=dev-acme-tfstate-<ACCOUNT_ID>" -backend-config="region=<REGION>"`.
- `infra/bootstrap`: the state bucket gets the account id **only for real AWS**
  (`var.aws_endpoint == null ? "${var.env}-acme-tfstate-${account_id}" : "${var.env}-acme-tfstate"`), so Floci's
  `local-acme-tfstate` is not renamed.
- New `infra/bootstrap/dev.tfvars` (committed; no secrets): `env = "dev"`, `region = "<REGION>"`,
  `aws_endpoint = null`. Do **not** name it `*.auto.tfvars`: auto-loading would also apply it to the Floci runs
  of `deploy-local.sh`, and `-var aws_endpoint=null` on the command line would be the *string* "null".
- Tests: new `infra/bootstrap/tests/` (mocked provider, `mock_data "aws_caller_identity"`): local names unchanged,
  dev names with the account id. In `envs/aws` tests: names contain the mock account id.

### A2. ECR lifecycle policy (small)
- `infra/bootstrap`: `aws_ecr_lifecycle_policy` keeping the newest 30 images. CD builds each deployment from the
  Artifactory jar, so rollback never needs an old image. Test: the rule exists and counts 30.

### A3. Deploy role (medium)
- `infra/bootstrap`, only for real AWS (`count = var.aws_endpoint == null ? 1 : 0`): role `csv-pipeline-deploy`,
  trusted only by `var.ci_principal_arn` (the CI user, Part B6), max session 1 h.
- Its policy covers what `tofu apply` of `envs/aws` and the image push need, scoped by name:
  S3 `*-acme-txn-*` and the state bucket; SQS `file-events*`, `results-audit`, `ops-alerts`; SNS
  `file-processing-results`, `ops-alerts`; DynamoDB `file-jobs`; Lambda `csv-converter`; logs
  `/aws/lambda/csv-converter`; CloudWatch alarms `csv-converter-*`; ECR push to `csv-converter`; IAM only on role
  `csv-converter-lambda` (create, put policy, pass role to Lambda); `sts:GetCallerIdentity`. KMS once A6 exists.
- Test: like `iam_policy_is_least_privilege`, the exact action list and the trust policy are asserted.
  The real check is the first `tofu apply` with this role (Part C): every `AccessDenied` is a missing line.

### A4. CD, smoke and large-file scripts per target (the largest slice)
- `scripts/deploy-release.sh`, `scripts/smoke-local.sh`, `scripts/large-file-local.sh`: new `TARGET=local|aws`
  (default `local`, so every existing call stays the same).
  - `local`: exactly today's behaviour.
  - `aws`: no `AWS_ENDPOINT_URL`; `infra/envs/aws` with the backend config above and `TF_VAR_region`; queue URLs
    used as returned (no `local_url` rewrite); ECR login against `<ACCOUNT_ID>.dkr.ecr.<REGION>.amazonaws.com`.
- Image build for both targets: `docker build --platform linux/amd64 --provenance=false …`. The function is
  `x86_64`, and Lambda has rejected image indexes with build attestations; Floci did not check either.
- `PLAN_ONLY=1`: run `tofu plan` and stop, so the first AWS deployment can be reviewed before anything changes.
- `Jenkinsfile.cd`: after the Floci stage passes, a stage *Deploy AWS dev* that runs only when the job setting
  `AWS_DEV_ENABLED=true` (JCasC; off until Part E). Same smoke test, same automatic rollback. Credentials: A5.
- Tests: the existing CD path, unchanged, with a throwaway CD job (CLAUDE.md "Test CD changes"); `TARGET=aws`
  with `PLAN_ONLY=1` against a mocked or absent account must fail cleanly ("no credentials"), not touch Floci.

### A5. Jenkins credentials for AWS (small)
- JCasC credential `aws-dev-ci` (username/password type, values from `AWS_DEV_CI_KEY_ID` / `AWS_DEV_CI_SECRET`
  in `platform/.env`; nothing in the repo). The AWS stage exchanges it for 1-hour credentials of the deploy role:
  `aws sts assume-role --role-arn arn:aws:iam::<ACCOUNT_ID>:role/csv-pipeline-deploy --role-session-name cd-$BUILD_NUMBER`.
- Test: a pipeline step `aws sts get-caller-identity` prints the assumed role, not the user.

### A6. KMS (if `KMS` = yes; medium)
- One key per environment with rotation on. Use it for both buckets (SSE-KMS with bucket keys), both SNS topics
  and the queues. Key policy: account root; the function role (decrypt and generate data keys); `s3.amazonaws.com`
  (S3 notifications into the encrypted queue), `sns.amazonaws.com` (delivery to the queues),
  `cloudwatch.amazonaws.com` (alarm notifications to `ops-alerts`).
- Remove the two Trivy exceptions (`AWS-0132`, `AWS-0095`); `scripts/check-infra.sh` must pass without them.
- Test: `tofu test` asserts encryption on each resource and the key policy principals.

### A7. Retention (after `RETENTION` is decided; small)
- `data-buckets`: lifecycle rules per prefix (`archive/`, `failed/`, `processed/`, `rejected/`) with the agreed
  days; versioning or Object Lock only if compliance asks for it. Test: the rules are asserted.

### A8. Smoke step 4 on AWS (small)
- Alarm emails cannot be read by a script. `envs/aws` gets `variable "alert_queue_name"` (default `null`), passed
  to the `operations-alarms` module, which already supports an SQS subscriber; `dev` sets `ops-alerts`, `prod`
  leaves it `null`. Add output `ops_alerts_queue_url` (as in `envs/local`).
- On AWS the alarm period is 300 s: run the smoke test with `ALARM_TIMEOUT=900`.

**Done with Part A when:** CI is green, Floci CD still deploys and passes its smoke test, and
`TARGET=aws PLAN_ONLY=1` fails only for lack of an account.

## Part B — AWS account setup (once, about an hour, console + CLI)
1. **Account** `<ACCOUNT_ID>`: root user with MFA, then never used again.
2. **Your access:** IAM Identity Center, a user with `AdministratorAccess` for this account;
   `aws configure sso --profile <ADMIN_PROFILE>`. Check: `aws sts get-caller-identity --profile <ADMIN_PROFILE>`.
3. **CloudTrail:** a trail for all regions (console: CloudTrail → Create trail). It records who changed what.
4. **Budget:** Billing → Budgets → monthly cost budget, e.g. $50, alert at 80 % to `<ALERT_EMAILS>`.
5. **Lambda concurrency quota:** must be at least 100 (new accounts sometimes start lower):
   `aws service-quotas get-service-quota --service-code lambda --quota-code L-B99A9384 --region <REGION> --profile <ADMIN_PROFILE>`;
   if lower, request an increase in the same console page.
6. **CI user** `csv-pipeline-ci`: IAM user without console access, whose only permission is
   `sts:AssumeRole` on `arn:aws:iam::<ACCOUNT_ID>:role/csv-pipeline-deploy`. Create an access key and put it into
   `platform/.env` (`AWS_DEV_CI_KEY_ID`, `AWS_DEV_CI_SECRET`), then `cd platform && docker compose up -d jenkins`.
7. **Cost tag:** Billing → Cost allocation tags → activate `project` (every resource is tagged
   `project=csv-pipeline` by the provider's `default_tags`).

## Part C — first deployment (by hand, from the laptop)
```bash
export AWS_PROFILE=<ADMIN_PROFILE> AWS_REGION=<REGION>
unset AWS_ENDPOINT_URL AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY   # never the Floci settings against AWS
aws sts get-caller-identity                                      # must show <ACCOUNT_ID>
```
1. **Bootstrap** in its own workspace (the default workspace's local state belongs to Floci: applying `dev` there
   would plan to replace the Floci resources):
   ```bash
   tofu -chdir=infra/bootstrap init
   tofu -chdir=infra/bootstrap workspace new dev        # later: workspace select dev
   tofu -chdir=infra/bootstrap plan -var-file=dev.tfvars \
     -var ci_principal_arn=arn:aws:iam::<ACCOUNT_ID>:user/csv-pipeline-ci -out=dev.plan
   tofu -chdir=infra/bootstrap apply dev.plan
   tofu -chdir=infra/bootstrap workspace select default # back to Floci
   ```
   Check: state bucket `dev-acme-tfstate-<ACCOUNT_ID>`, ECR repository `csv-converter`, role `csv-pipeline-deploy`.
   Back up `infra/bootstrap/terraform.tfstate.d/dev/` (git-ignored, on the laptop only).
2. **Review the plan** of the environment, using the deploy role, as CD will:
   ```bash
   TARGET=aws PLAN_ONLY=1 VERSION=<latest release> scripts/deploy-release.sh
   ```
   Read it line by line: it is the first apply of these modules anywhere. Expect only creations.
3. **Deploy:** `TARGET=aws VERSION=<latest release> scripts/deploy-release.sh`. Then check the image format:
   `aws ecr batch-get-image --repository-name csv-converter --image-ids imageTag=<tag> --query 'images[0].imageManifestMediaType'`
   must be a single image manifest (`…docker.distribution.manifest.v2+json` or `…oci.image.manifest.v1+json`),
   not an index.
4. **Alert emails:** each address in `alert_emails` receives "AWS Notification - Subscription Confirmation"; confirm.
   Check: `aws sns list-subscriptions-by-topic --topic-arn <ops_alerts_topic_arn>` shows no `PendingConfirmation`.
5. **Smoke test:** `TARGET=aws ALARM_TIMEOUT=900 scripts/smoke-local.sh` → `PASS`.

If anything fails: fix it in the repository (a missing IAM action goes into the policy **and** its `tofu test`),
release it through CI, and deploy again. Do not fix things in the console (NFR5).

## Part D — acceptance checks (things Floci could not prove)
| Check | How | Pass when |
|---|---|---|
| IAM complete | `aws logs filter-log-events --log-group-name /aws/lambda/csv-converter --filter-pattern AccessDenied` | no events |
| Notifications and queue policies | smoke steps 1 and 3 | events arrive in `results-audit` |
| JVM | smoke step 6 | `JIT stops at level 4, max heap ~1741 MiB` |
| 1 GB worst case | `TARGET=aws ROW_STYLE=narrow scripts/large-file-local.sh 1024` (uploads ~1 GB from the laptop) | job finishes; duration under ~90 s |
| Memory, cold start | `aws logs filter-log-events --log-group-name /aws/lambda/csv-converter --filter-pattern REPORT --query 'events[-5:].message'` | `Max Memory Used` under ~1.6 GB; note `Init Duration` |
| Errors alarm and rollback | once Part E is on: run CD with a deliberately broken release (e.g. `0.0.25`, if still in Artifactory) | smoke fails, CD rolls back, `csv-converter-errors` email arrives (ALARM, later OK) |
| DLQ alarm and redrive | send a poison message to `file-events` (runbook, Phase 9); follow the runbook's DLQ redrive procedure | email arrives; poison message read and deleted; alarm clears |
| Cost | Cost Explorer, filter tag `project = csv-pipeline`, after a week | in line with the estimate below |

Record the measured numbers (duration, memory, cold start) in ADR 0016 under "Measured on AWS".

## Part E — automatic deployments to AWS dev
1. Set `AWS_DEV_ENABLED=true` for `csv-pipeline-cd` (JCasC), rebuild Jenkins.
2. Push any change to `main`. Expect: CI publishes → CD deploys Floci → CD deploys AWS `dev` → both smoke tests pass.
3. Update the runbook (AWS section: access, console paths, Logs Insights queries from the Phase 8 section) and
   `docs/handover.md` ("never applied" is no longer true), README status, CLAUDE.md.

## Later — production
- A separate `prod` account: Parts B, C and E again with `env = "prod"`, `alert_queue_name = null`, and a manual
  approval step in `Jenkinsfile.cd` before the prod stage.
- Partner access (`PARTNERS`) and downstream subscriptions (`CONSUMERS`): bucket and topic policies, each with a
  `tofu test`.
- Scheduled `tofu plan` against each environment, alerting on any difference (drift; NFR5).

## Taking `dev` down again
```bash
export AWS_PROFILE=<ADMIN_PROFILE> AWS_REGION=<REGION>; unset AWS_ENDPOINT_URL
aws dynamodb update-table --table-name file-jobs --no-deletion-protection-enabled
aws s3 rm s3://dev-acme-txn-inbound-<ACCOUNT_ID> --recursive
aws s3 rm s3://dev-acme-txn-outbound-<ACCOUNT_ID> --recursive
tofu -chdir=infra/envs/aws destroy   # after init with the backend config of A1
```
The bootstrap resources (state bucket, ECR, deploy role) can stay; they cost almost nothing.

## Cost estimate (dev; check with the AWS Pricing Calculator)
Assumption: 50 files a day of 50 MB on average.

| Item | Monthly |
|---|---|
| Lambda: ~2.5 s x 2 GB per file, ~7,500 GB-s | well under $1 |
| S3: ~5 GB/day of new data, growing until `RETENTION` deletes it | ~$3 the first month, then more |
| KMS: one key | ~$1 |
| CloudWatch: 5 custom metrics, 3 alarms, logs kept 14 days | ~$2–3 |
| SQS, SNS, DynamoDB on demand, ECR (30 images) | ~$1 |
| **Total** | **roughly $10–15**, mostly storage. A 1 GB file costs about $0.002 of Lambda time |

## Effort
| Part | Size |
|---|---|
| Worksheet | one conversation |
| A1, A2, A5, A8 | one session |
| A3, A4 | one to two sessions (A4 is the largest) |
| A6, A7 | one session, once decided |
| B | about an hour |
| C, D, E | one session |
