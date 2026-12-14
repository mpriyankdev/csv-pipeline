# Runbook

## Prerequisites (developer laptop)
| Tool | Version used | Check |
|---|---|---|
| Docker Desktop | 29.x, ≥ 8 GB RAM allocated (16 GB here) | `docker info` |
| JDK | 25 | `java -version` |
| Maven | 3.9.x (the project ships a wrapper) | `mvn -v` |
| OpenTofu | 1.13.x | `tofu version` |
| AWS CLI | v2 | `aws --version` |
| git | any | |

> Keep the repo **outside OneDrive** (e.g. `C:\dev\csv-pipeline`): syncing `target/`, `.terraform/`
> and state files causes locks and corruption.

## Phase 1 — Start the platform
```bash
cd platform
cp .env.example .env            # then set real passwords
docker compose up -d --build    # first build of the Jenkins image takes a few minutes
```
Wait until healthy:
```bash
curl -s localhost:4566/_floci/health | head -c 30      # {"status":"UP"...
curl -s localhost:8082/artifactory/api/system/ping      # OK   (~90 s on first boot)
curl -s -o /dev/null -w '%{http_code}\n' localhost:8080/login   # 200
```

| Container | Purpose | Port(s) |
|---|---|---|
| `floci` | AWS emulator | 4566 API |
| `floci-aws-ui` | started *by Floci* on first use: web console (do not publish 4500 on `floci`) | 4500 |
| `floci-aws-ecr-registry` | started *by Floci*: backing registry for ECR | 5100 |
| `floci-aws-<fn>-*` | started *by Floci*: one per warm Lambda | – |
| `artifactory` + `artifactory-db` | Maven repository (Artifactory 7 requires PostgreSQL) | 8082 UI/API, 8081 |
| `jenkins` | CI/CD, configured by `jenkins/casc/jenkins.yaml` | 8080 |

### Artifactory one-time setup
1. Repositories (declarative, idempotent — Artifactory OSS has no repository REST API, but accepts YAML config):
   ```bash
   curl -u admin:password -X PATCH -H 'Content-Type: application/yaml' \
        http://localhost:8082/artifactory/api/system/configuration -T platform/artifactory/repositories.yml
   ```
2. **Manual (UI-only in OSS):** open http://localhost:8082, log in `admin` / `password`,
   set a new admin password when prompted, then
   - *Administration → User Management → Users → New User*: `jenkins-deployer`,
     password = `ARTIFACTORY_PASSWORD` from `platform/.env`.
   - *Administration → User Management → Permissions → New Permission* `ci-deploy`:
     repositories `libs-release-local`, `libs-snapshot-local`, `maven-central-remote`;
     user `jenkins-deployer` with **Read, Annotate, Deploy/Cache**.
3. Verify:
   ```bash
   curl -u jenkins-deployer:<password> http://localhost:8082/artifactory/api/repositories
   ```

### Jenkins
http://localhost:8080 — user `admin`, password `JENKINS_ADMIN_PASSWORD` from `platform/.env`.
Everything comes from `jenkins/casc/jenkins.yaml`: users, tools `jdk25` and `maven3`, credentials
`artifactory` and `floci-aws`, the managed Maven settings, and the `csv-pipeline` job. Change it there,
then run `docker compose up -d --build jenkins`. The configuration is baked into the image at
`/usr/share/jenkins/casc`; it no longer lives in the `jenkins-home` volume (ADR 0013).

## Phase 2 — Build, deploy and smoke-test the Lambda on Floci
One command, from an empty Floci or as an update (about 2 minutes from empty):
```bash
scripts/deploy-local.sh      # bootstrap (ECR) -> mvn clean verify -> image -> push -> tofu apply
scripts/smoke-local.sh       # golden file -> golden outputs, archive, job record, event; duplicate skipped;
                             # broken file -> failed/ + .error.json, files-failed alarm -> ops-alerts;
                             # poison message -> DLQ; JVM settings line (JIT 4); DLQ unchanged -> PASS (1-2 min)
```
What the deploy script does, step by step:

| Step | Command (inside the script) | Why |
|---|---|---|
| Bootstrap | `tofu -chdir=infra/bootstrap apply` | The ECR repository must exist before the image can be pushed |
| Build | `cd app && ./mvnw clean verify` | `clean`: `copy-dependencies` never deletes stale jars from `target/lib` |
| Image | `docker build app/` with tag `<git-sha>[-dirty]-<utc>` | A unique tag per build makes tofu update the function (ADR 0008) |
| Push | `docker push localhost:4566/000000000000/us-east-1/csv-converter:<tag>` | Then the local copy is deleted, so Floci really pulls from ECR |
| Deploy | `tofu -chdir=infra/envs/local apply -var image_tag=<tag>` | Creates or updates the buckets, queues, IAM, Lambda and mapping |

Try it by hand:
```bash
aws s3 cp my.csv "s3://local-acme-txn-inbound/incoming/partner-a/2026-12-13/my.csv"
aws s3 ls s3://local-acme-txn-outbound/ --recursive                  # ~1 s later: processed/.../my.psv
                                                                     # (+ rejected/.../my.rejected.csv if rows were invalid)
MSYS_NO_PATHCONV=1 aws logs tail /aws/lambda/csv-converter           # Lambda logs (Git Bash needs the flag)
# one line per file: "Converted s3://... status=PARTIALLY_SUCCEEDED rows=8 valid=3 rejected=5"
```

Check for drift (expect `No changes`):
```bash
tofu -chdir=infra/envs/local plan -var image_tag=$(tofu -chdir=infra/envs/local output -raw image_uri | sed 's/.*://')
```

Tear down and rebuild:
```bash
tofu -chdir=infra/envs/local destroy -var image_tag=x && tofu -chdir=infra/bootstrap destroy
scripts/deploy-local.sh
```

Lambda timing: a cold start (image pull + Spring) takes 2–3 s; a warm invocation takes milliseconds. A
failed message is retried only after the queue visibility timeout (6 × Lambda timeout = 6 min).

## Phase 3/4 — What a file produces
Rules and formats: `docs/requirements.md`, ADR 0009 (conversion) and ADR 0010 (lifecycle). Worked examples
(input and exact outputs): `app/src/test/resources/golden/<case>/`.

| Input | Job status | outbound `processed/…/<name>.psv` | outbound `rejected/…/<name>.rejected.csv` | inbound copy |
|---|---|---|---|---|
| All rows valid | `SUCCEEDED` | ✅ | – | `archive/` |
| Some rows invalid | `PARTIALLY_SUCCEEDED` | ✅ valid rows | ✅ invalid rows + reasons | `archive/` |
| Every row invalid | `FAILED` "no valid rows" | – | ✅ | `failed/` + `.error.json` |
| Empty / header only / bad header / not UTF-8 / unclosed quote | `FAILED` with the reason | – | – | `failed/` + `.error.json` |
| Overwritten before or while being processed | `SUPERSEDED` | – (the newer upload produces them) | – | – |
| Same bytes again (duplicate) | unchanged, no new event | – | – | removed from `incoming/` |

- Copies are kept at `archive/<upload date>/<etag>/<path>/<name>.csv` and `failed/<upload date>/<etag>/<path>/<name>.csv`.
  The source is deleted from `incoming/` at the end.
- Every finished job has a DynamoDB item in `file-jobs` and one event on `file-processing-results`
  (visible in the `results-audit` queue). The `outputs` map in both says exactly where everything went.
- A FAILED file is a business outcome: it is never retried and never reaches the DLQ. Only *errors*
  (for example S3 unavailable) are retried, 3 times, and then go to the DLQ.

**"I uploaded a file and nothing appeared."**
1. Is it under `incoming/` and does it end in `.csv`? Other keys never trigger the Lambda.
2. Look at its job (next section), or `MSYS_NO_PATHCONV=1 aws logs tail /aws/lambda/csv-converter --since 10m | grep -E 'Converted|Skipping'`.
3. No job item and no log line: look at the queues, the DLQ and the Floci log (troubleshooting below).

## Phase 4 — Operating the job lifecycle
```bash
# The job of a file: jobId = <bucket>/<key>#<etag without quotes>
ETAG=$(aws s3api head-object --bucket local-acme-txn-inbound --key incoming/p1/x.csv --query ETag --output text | tr -d '"')
aws dynamodb get-item --table-name file-jobs --consistent-read \
  --key "{\"jobId\":{\"S\":\"local-acme-txn-inbound/incoming/p1/x.csv#$ETAG\"}}"
# (once processed, incoming/ no longer has the file: take the ETag from the archive/ or failed/ key, or scan:)
aws dynamodb scan --table-name file-jobs --filter-expression "objectKey = :k" \
  --expression-attribute-values '{":k":{"S":"incoming/p1/x.csv"}}' --query 'Items[].[status.S,etag.S,finishedAt.S]'

# Result events as downstream sees them (SNS envelope; the event JSON is in "Message")
aws sqs receive-message --queue-url http://localhost:4566/000000000000/results-audit --max-number-of-messages 10

scripts/large-file-local.sh 200   # NFR1 check: 200 MB through the deployed Lambda (about 20 s in total)
```

**Reprocess the same bytes** (for example after fixing a bug that wrongly FAILED a file; ADR 0010, option A).
Identical bytes are skipped by design, so the job record has to go first:
```bash
JOB='local-acme-txn-inbound/incoming/p1/x.csv#<etag>'
aws dynamodb delete-item --table-name file-jobs --key "{\"jobId\":{\"S\":\"$JOB\"}}"
aws s3 cp s3://local-acme-txn-inbound/failed/<date>/<etag>/p1/x.csv s3://local-acme-txn-inbound/incoming/p1/x.csv
```
A *corrected* file needs none of this: different content means a new job, so just upload it.

**Job stuck in `IN_PROGRESS`.** Look at `leaseUntil` (epoch milliseconds) and `attempt`.
- Before `leaseUntil`, an invocation is working (or has just died). After it, the next delivery takes over as
  `attempt+1`.
- If the message reached the DLQ instead (3 *errors*), the Lambda log shows the exception.
- Once the cause is fixed, redrive the DLQ message (below). The lifecycle continues from wherever it stopped.

**DLQ redrive** (alarm `csv-converter-dlq-not-empty`). The DLQ holds two kinds of messages:
- **Poison messages** (ADR 0016): bodies that are not a readable S3 notification. The function sent them there at
  once, with the attribute `poisonReason` (and `originalMessageId`). Retrying can never help: read them, find
  out who sends such messages to `file-events`, then **delete** them. Never redrive them; they would come straight back.
- **Failed 3 times** (no `poisonReason`): real files that hit an *error*. Read why: the Lambda log for their
  `messageId`.
```bash
aws sqs receive-message --queue-url "$DLQ" --max-number-of-messages 10 --visibility-timeout 30 \
  --message-attribute-names All --query 'Messages[].[MessageAttributes.poisonReason.StringValue, Body]'
```
Fix the cause, then move the (non-poison) DLQ messages back to `file-events`:
```bash
DLQ=http://localhost:4566/000000000000/file-events-dlq
aws sqs start-message-move-task \
  --source-arn arn:aws:sqs:us-east-1:000000000000:file-events-dlq \
  --destination-arn arn:aws:sqs:us-east-1:000000000000:file-events
aws sqs list-message-move-tasks --source-arn arn:aws:sqs:us-east-1:000000000000:file-events-dlq  # COMPLETED, n moved
```
Always pass `--destination-arn`. Without it a message goes back to the queue it came from, and one that was
put into the DLQ by hand came from nowhere: the task then "completes" having moved 0 messages. Redriving
is safe: every lifecycle step is idempotent (ADR 0010), so a file that already finished is skipped. The alarm
clears about one period after the DLQ is empty.

**Tests.** `./mvnw verify` runs unit tests (`*Test`) and integration tests (`*IT`) against a Floci
container started by Testcontainers, so Docker must be running (about 35 s). `-DskipITs` skips the ITs.

## Phase 5 — Infrastructure: remote state, modules, tests
Layout (ADR 0012): `infra/bootstrap` (ECR repository, state bucket; local state), `infra/modules/*` (the
resources), `infra/envs/local` (Floci wiring; remote state) and `infra/envs/aws` (real-AWS wiring, never applied).
Every `tofu` command below needs the Floci variables from "Handy AWS CLI setup".

**First time on a new machine or after `docker compose down -v`.** Run `scripts/deploy-local.sh`. It applies
the bootstrap stack first, which (re)creates the state bucket. `tofu init` in an env then finds its state in
`s3://local-acme-tfstate/envs/local/terraform.tfstate`. Never copy a `terraform.tfstate` around: the deploy
script refuses to run if one appears in `infra/envs/local`.

**Plan or apply by hand:**
```bash
cd infra/envs/local
TAG=$(tofu output -raw image_uri | sed 's/.*://')   # keep the deployed image
tofu plan -var image_tag=$TAG
```

**Tests: no Floci needed, seconds each.** Run them after every change in `infra/`:
```bash
for d in infra/modules/* infra/envs/aws infra/envs/local; do tofu -chdir=$d init -backend=false -input=false >/dev/null; tofu -chdir=$d test; done
```
They assert the security baseline and the IAM action list exactly. A new permission must change
`modules/converter-lambda/tests/security.tftest.hcl` as well: that is the review step.

**Adding a resource.** Put it in the module that owns its responsibility (ADR 0012 table), expose what others
need as outputs, and extend that module's test. Moving or renaming an existing resource needs a `moved` block,
and the plan must then say "has moved to", never "destroy" plus "create".

**Restore an earlier state version** (after a bad apply, migration or manual edit):
```bash
aws s3api list-object-versions --bucket local-acme-tfstate --prefix envs/local/terraform.tfstate \
  --query 'Versions[].[VersionId,LastModified,Size]' --output text | tr -d '\r' | head
aws s3api get-object --bucket local-acme-tfstate --key envs/local/terraform.tfstate --version-id <id> old.tfstate
cd infra/envs/local && tofu state push -force ../../../old.tfstate   # then: tofu plan, and check it
```

**Destroy and rebuild the local environment** (about 2 + 2.5 minutes; bootstrap, ECR images and state bucket stay):
```bash
cd infra/envs/local && tofu destroy -var image_tag=$(tofu output -raw image_uri | sed 's/.*://')
cd ../../.. && scripts/deploy-local.sh && scripts/smoke-local.sh
```

## Phase 6 — CI pipeline (Jenkins → Artifactory)
Design: ADR 0013. Job `csv-pipeline CI` (multibranch) at http://localhost:8080/job/csv-pipeline/.

**Trigger a build.** Push to GitHub: Jenkins checks for new commits every 2 minutes and builds each changed branch.
To build sooner, open the job and click **Scan Multibranch Pipeline Now**. Rebuilding the same commit is harmless.

**Read a build.**
- Build description: `<version> @ <commit>`.
- Test results: the **Tests** tab (unit and integration tests).
- Coverage: the **Coverage** tab.
- Security reports: the build's artifacts, as `app/target/security/trivy-*.json`.

The stage view shows which gate failed. In parallel stages, search the log for `Failed in branch`.

**Run the gates before pushing** (same commands as CI):
```bash
cd app && ./mvnw verify                         # unit + integration tests (Docker must run)
scripts/check-infra.sh                          # tofu fmt / validate / test
```
Trivy is only in the Jenkins image. Run that image once against your checkout. This takes about 3 minutes,
mostly downloading the vulnerability databases, and it needs `app/target/lib` from a local `./mvnw clean verify`.
(CI workspaces are wiped after every build, so there is nothing to scan there.)
```bash
MSYS_NO_PATHCONV=1 docker run --rm --entrypoint scripts/security-scan.sh -v "C:/dev/csv-pipeline:/src" -w /src \
  -e TRIVY_CACHE_DIR=/tmp/trivy acme/jenkins:local
```

**A Trivy finding fails the build.**
- *Vulnerable dependency* (`dependencies`): upgrade it (a fixed version exists, or the gate would not fail).
- *Misconfiguration* (`infrastructure`): fix it, or, if it is a deliberate decision recorded in an ADR, add an
  exception directly above the resource:
  ```hcl
  # <why, which ADR>
  #trivy:ignore:AWS-0095:exp:2027-06-30
  resource "aws_sns_topic" "results" {
  ```
  Use the colon form `:exp:`. The bracket form `[exp:...]` is accepted but never expires.
- *Secret* (`secrets`): remove it from the code and **rotate it**. It is already in the public git history.
  To rewrite that history, see GitHub's guide on removing sensitive data.

**Releases.** Only `main` publishes, after every gate is green:
- Version `0.1.<commit count>` goes to `libs-release-local/com/acmebank/csv-converter/<version>/`.
- Raise the `0.1` part with `RELEASE_LINE` in the `Jenkinsfile`.

To trace a release back to its build:
```bash
curl -s -u "$ARTIFACTORY_USER:$ARTIFACTORY_PASSWORD" \
  "http://localhost:8081/artifactory/api/storage/libs-release-local/com/acmebank/csv-converter/0.1.21/csv-converter-0.1.21-lambda.zip?properties"
# -> git.sha, build.url, build.number. Checksum: same URL without ?properties (checksums.sha256), or <file>.sha256
```

**"already published from commit X, not Y".** `main` was rewritten (force-push, or a rebase of pushed
commits), so a commit count now belongs to a different commit. Releases are immutable, so nothing is
overwritten. Fix it in one of two ways:
- restore the old history (preferred), or
- add a commit, so `main` reaches a version number that is not yet taken.

Never delete releases to make the build pass: CD and environments may already use them.

## Phase 7 — CD pipeline (Artifactory → ECR → Floci)
Design and reasons: ADR 0014. Job `csv-pipeline-cd` (http://localhost:8080/job/csv-pipeline-cd/).

**Normal flow, no clicks.** A push to `main` → CI publishes `0.1.<n>` → CI starts CD → CD deploys it and runs
the smoke test. A CI rebuild of an already-published commit does not redeploy ("Not deploying: … already-published").

**Deploy a specific release** (also: roll back by hand). Jenkins → `csv-pipeline-cd` → *Build with Parameters*
→ `VERSION` = `0.1.24` (or `latest`). The same from a laptop, with the platform env loaded:
```bash
set -a; . platform/.env; set +a                      # ARTIFACTORY_USER / ARTIFACTORY_PASSWORD
ARTIFACTORY_URL=http://localhost:8081/artifactory scripts/deploy-release.sh 0.1.24
```
Without Trivy on the laptop the image scan is skipped with a warning (`IMAGE_SCAN=required` makes that an error).

**What is running?**
```bash
ARN=$(aws lambda get-function --function-name csv-converter --query Configuration.FunctionArn --output text | tr -d '\r')
aws lambda list-tags --resource "$ARN"               # app.version, app.git-sha
aws lambda get-function --function-name csv-converter --query Code.ImageUri --output text
```
`0.1.0-SNAPSHOT` = a laptop build (`deploy-local.sh`); `unknown`/missing = deployed before Phase 7. The CD build
description says the same: `0.1.25 (was 0.1.24) @ bd102f9308b0`.

**Reading a CD result**
| Result | Meaning | Action |
|---|---|---|
| green | deployed, smoke test passed, image clean | none |
| yellow (UNSTABLE) | deployed and working; image has fixable HIGH CVEs | bump the base image (below) when AWS has patched it |
| red, "Nothing was changed" | refused (snapshot, unknown version, checksum mismatch, no `git.sha`) or image blocked (fixable CRITICAL) | read the ERROR line; the old release still runs |
| red, "rolled back to X" | the new release failed its smoke test; X was redeployed and passed | fix the release; X is running |
| red, "NO rollback" | smoke failed and the previous version was not a release (SNAPSHOT, none) | **broken release is running**: deploy a known-good version by hand now |
| red, "rollback to X FAILED" | both broken | deploy another known-good version; check the DLQ |

The image scan report is archived on each build (`deploy.properties.image-scan.json`, `rollback.properties.image-scan.json`).

**After a failed deployment, check the queues.** A broken deployment uses up the retries of every message in
flight (3 receives, then the DLQ). Files usually succeed on the restored release a few minutes later
(visibility timeout); anything in `file-events-dlq` needs the DLQ redrive procedure (Phase 4 section).

**Bump the base image** (clears the yellow builds once AWS publishes patched packages):
```bash
docker pull public.ecr.aws/lambda/java:25
docker image inspect public.ecr.aws/lambda/java:25 --format '{{index .RepoDigests 0}}'
trivy image --quiet --scanners vuln --ignore-unfixed --severity HIGH,CRITICAL public.ecr.aws/lambda/java:25
```
If the new digest has fewer findings, put it in the `FROM` line of `app/Dockerfile` and push: CI → CD deploys it.

## Phase 8 — Logs, metrics and alarms
Design and reasons: ADR 0015.

**Follow one file.** Every log line written while a file is processed carries `jobId`, `objectKey`,
`attempt`, `messageId` and `service.version` (the release). Locally:
```bash
MSYS_NO_PATHCONV=1 aws logs tail /aws/lambda/csv-converter --since 1h --format short | cut -d' ' -f2- \
  | grep '"objectKey":"incoming/partner-a/2026-12-13/my.csv"' | jq -c '{t: ."@timestamp", attempt, message}'
```
On AWS, in CloudWatch Logs Insights:
```
fields @timestamp, attempt, messageId, message
| filter objectKey = "incoming/partner-a/2026-12-13/my.csv"
| sort @timestamp
```
A file with several `messageId`s was delivered more than once; one with several `attempt`s was retried after
a failure. The "Converted" line holds the result: status, row counts, `durationMs`.

**Metrics** (namespace `AcmeBank/CsvConverter`, dimension `FunctionName=csv-converter`, one value per finished
file): `FilesProcessed`, `FilesFailed`, `RowsProcessed`, `RowsRejected`, `DurationMs`.
```bash
aws cloudwatch get-metric-statistics --namespace AcmeBank/CsvConverter --metric-name RowsRejected \
  --dimensions Name=FunctionName,Value=csv-converter --statistics Sum --period 3600 \
  --start-time "$(date -u -d '-1 day' +%FT%TZ)" --end-time "$(date -u +%FT%TZ)"
```
They are best effort: a lost value is possible, a double count is not. For exact figures, use the job table.
`Metrics not recorded (...)` in the log means one was lost.

**Alarms.** All three notify topic `ops-alerts` when they fire and when they clear. Locally the notifications
land in the `ops-alerts` queue; on AWS they go to `alert_emails`. Set those in `infra/envs/aws/alerts.auto.tfvars`
(`*.auto.tfvars` is git-ignored; a plain `*.tfvars` is not). Each address must confirm AWS's subscription
email once.

| Alarm | What happened | What to do |
|---|---|---|
| `csv-converter-files-failed` | a partner file ended FAILED (bad header, no valid rows) | `failed/` holds the file and its `.error.json`; contact the partner. The pipeline is fine. |
| `csv-converter-dlq-not-empty` | a message failed 3 times (that file was not processed), or a poison message arrived | **DLQ redrive** (Phase 4 section): poison messages (`poisonReason`) are read and deleted, the others redriven once the cause is fixed |
| `csv-converter-errors` | the function crashed, timed out, ran out of memory or could not start | Lambda log; a recent deployment? see Phase 7 (roll back) |

```bash
aws cloudwatch describe-alarms --alarm-name-prefix csv-converter \
  --query 'MetricAlarms[].[AlarmName,StateValue,StateUpdatedTimestamp]' --output table
aws sqs receive-message --queue-url http://localhost:4566/000000000000/ops-alerts --max-number-of-messages 10
```
On Floci, the errors alarm never fires (Floci produces no `AWS/Lambda` metrics); `tofu test` covers it.
The `ops-alerts` queue keeps 14 days of notifications; purge it whenever you like.
The smoke test (step 4) expects `files-failed` to fire for its broken file. It needs up to about a minute.
If the alarm is still firing from a run less than a minute earlier, the step says so rather than failing.

## Phase 9 — Large files, poison messages, JVM, base image
Design and reasons: ADR 0016.

**Large-file check** (NFR1). Generates, uploads and waits for one file; run it after changes to parsing, the
duplicate table, memory or JVM flags:
```bash
scripts/large-file-local.sh 1024                    # wide rows (~107 bytes): ~9.6 M rows
ROW_STYLE=narrow scripts/large-file-local.sh 1024   # shortest valid rows: ~17.6 M rows, the worst case
docker stats --no-stream $(docker ps -q --filter name=floci-aws-csv-converter)   # peak memory, while it runs
```
Reference at 2048 MB on Floci (laptop): narrow 1 GB in about 40 s, about 0.8 GiB peak; wide 1 GB in about
30 s. The function is sized 2048 MB / 180 s in both environments (a `tofu test` run keeps it there).
Much slower than that? Check the smoke test's step 6 line first (JIT level).

**JVM settings.** One line per cold start says what the JVM really runs with:
`JVM settings: JIT stops at level 4, max heap 1747 MiB, GC Copy+MarkSweepCompact, AOT cache /var/lang/app.aot`.
Level 1 means the Lambda runtime's C1-only default is back (large files about 2.5x slower): the image lost
`JAVA_TOOL_OPTIONS=-XX:+TieredCompilation`, or a new base image changed its bootstrap. Smoke step 6 fails then.
Floci gets `AWS_LAMBDA_INITIALIZATION_TYPE=on-demand` from `envs/local`, so its JVM starts like on AWS.
```bash
MSYS_NO_PATHCONV=1 aws logs tail /aws/lambda/csv-converter --since 1h | grep -o 'JVM settings: [^"]*' | tail -1
MSYS_NO_PATHCONV=1 aws logs tail /aws/lambda/csv-converter --since 1h | grep -o 'Started CsvConverterApplication[^"]*'
```

**Poison messages.** A message on `file-events` that is not a readable S3 notification goes straight to the DLQ
with `poisonReason`, logged as `can never be processed, sent to the dead-letter queue`. The DLQ alarm fires.
Read and delete it (DLQ redrive, Phase 4 section). If the DLQ is unreachable the log says
`the dead-letter queue is unreachable: retried`, and the message takes the normal path (3 deliveries, then DLQ).

**Base image check** (why CD is UNSTABLE). The Trivy gate reports fixable HIGH findings in the AWS base image's
OS packages. We do not patch them in our image (no `dnf upgrade`, ADR 0014); we move to a newer digest once AWS
ships the fixes. To check, inside Jenkins (it has Trivy and the Docker socket):
```bash
docker pull public.ecr.aws/lambda/java:25 && docker inspect --format '{{index .RepoDigests 0}}' public.ecr.aws/lambda/java:25
docker exec jenkins trivy image --quiet --scanners vuln --ignore-unfixed --severity HIGH,CRITICAL \
  public.ecr.aws/lambda/java@sha256:<digest>
```
Fewer findings? Put the digest into `app/Dockerfile`, then deploy and smoke-test locally: step 6 shows whether
the bootstrap still behaves as we rely on. Same findings? Keep the pinned digest: a new digest is a change with
risk and no benefit. Checked 2026-12-14: the newest digest had the same 30 HIGH, same Java and bootstrap.

**Floci does not enforce the function timeout.** An invocation that runs too long is not stopped and logs no
"Task timed out"; only the job lease and SQS redelivery end it. Timeouts can only be reasoned about locally,
not observed.

## Floci ECR — pushing an image by hand
Floci runs with `FLOCI_SERVICES_ECR_URI_STYLE=path`, so one address works for push, pull and the Lambda `ImageUri`:
```bash
aws ecr get-login-password | docker login -u AWS --password-stdin localhost:4566
docker tag <img> localhost:4566/000000000000/us-east-1/<repo>:<tag>
docker push      localhost:4566/000000000000/us-east-1/<repo>:<tag>
# Lambda ImageUri: localhost:4566/000000000000/us-east-1/<repo>:<tag>
```
Do **not** use the `000000000000.dkr.ecr.us-east-1.localhost:4566/...` form. Docker Engine 29+ treats
`*.localhost` as HTTPS, so the pull fails with "server gave HTTP response to HTTPS client" (ADR 0002, correction).

## Handy AWS CLI setup for Floci
```bash
export AWS_ACCESS_KEY_ID=test AWS_SECRET_ACCESS_KEY=test AWS_DEFAULT_REGION=us-east-1
export AWS_ENDPOINT_URL=http://localhost:4566
```
(PowerShell: `$env:AWS_ENDPOINT_URL="http://localhost:4566"` etc.)

The Windows `aws.exe` prints **CRLF** line endings. In Git Bash loops over `--output text`, strip them
(`... | tr -d '\r' | while read ...`), or IDs arrive with a hidden `\r` and are rejected ("Invalid version id").

## Troubleshooting
**A job just added to `jenkins/casc/jenkins.yaml` is missing after `docker compose up -d --build jenkins`**,
although the log says `createOrUpdateConfig for <job>` and `/var/jenkins_home/jobs/<job>/config.xml` exists.
Job DSL writes the new job while Jenkins is still loading its job list, which was read earlier. Reload the
configuration once (Manage Jenkins → Configuration as Code → *Reload existing configuration*) or restart
Jenkins again; from then on it loads normally.

**Artifactory never comes up; its log shows `password authentication failed for user "artifactory"`.**
`ARTIFACTORY_DB_PASSWORD` in `.env` was changed after the `artifactory-db-data` volume was created.
Postgres applies `POSTGRES_PASSWORD` only when it first creates its data directory, so the old
password is still in the database. Sync it without losing data, then restart Artifactory:
```bash
docker exec artifactory-db sh -c 'echo "ALTER USER artifactory PASSWORD :'"'"'pw'"'"';" | psql -q -U artifactory -d artifactory -v pw="$POSTGRES_PASSWORD"'
docker restart artifactory
```

**Artifactory UI stays blank, although `api/system/ping` returns `OK`.**
`frontend-service.log` repeats `First-time entitlement fetch failed: 12 UNIMPLEMENTED ... 404`.
The OSS image has no JFConnect service, but `system.yaml` enables it by default, so the UI backend
waits for entitlements forever. `docker-compose.yml` sets `JF_JFCONNECT_ENABLED=false` to prevent
this; if it reappears, check that variable is still present and recreate the container
(`docker compose up -d artifactory`).

**Lambda never runs; the Floci log shows `failed to resolve reference ... http: server gave HTTP response to HTTPS client`.**
The function's `ImageUri` uses the `*.localhost` form. Check that `FLOCI_SERVICES_ECR_URI_STYLE=path` is set
on the `floci` service, recreate it (`docker compose up -d floci`), then run `scripts/deploy-local.sh` again.
Look at the Floci log (`docker logs floci | grep -E 'ESM|Pulling|Launch'`) whenever messages stay "in flight".

**Messages pile up and the output never appears, but nothing errors.** Floci may be running an *old* local
image: with `prefer-local-images` it uses any local image with the exact `ImageUri` name. Always deploy
with a new tag (the script does).

**`tofu` fails with "Error acquiring the state lock".** Another `plan` or `apply` is running, or one was
killed and left its lock. The message shows who holds it and when it was taken. Only if that run is really
gone: `tofu force-unlock <Lock ID>` (or delete the `envs/local/terraform.tfstate.tflock` object).

**`tofu init` fails with "No valid credential sources found".** The Floci variables are not set in this
shell (see "Handy AWS CLI setup"). The S3 backend needs them even though Floci accepts any key.

**`tofu init` fails because the bucket `local-acme-tfstate` does not exist.** Floci's data was reset. Run
`scripts/deploy-local.sh`: the bootstrap recreates the bucket before `init` runs.

**A tofu test fails with `"role" (...) is an invalid ARN`.** A mocked computed ARN is a random string.
Give the resource type realistic defaults in the test's `mock_provider` block (`mock_resource ... { defaults = { arn = ... } }`).

**A change to `jenkins/casc/jenkins.yaml` has no effect.** The image was not rebuilt (`up -d` alone keeps
the old image): run `docker compose up -d --build jenkins`. Then check `docker logs jenkins` for
`ConfigurationAsCode` errors: a bad key fails the configuration load.

**Integration tests fail in Jenkins with `Can not connect to Ryuk at 172.17.0.1` or "connection refused".**
`TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal` is missing from the `jenkins` service in
`docker-compose.yml`. Recreate the container: `docker compose up -d jenkins`.

**Builds fail resolving a new dependency, and the Artifactory log shows 429 from `repo.maven.apache.org`.**
Maven Central rate-limits an IP that sends too many requests (it blocked this machine for 30 minutes once,
when Trivy resolved POMs itself). Wait for the `Retry-After` period. Keep `--offline-scan` on Trivy's
`fs`/`rootfs` scans.

**The scan of a multibranch job finds a branch but builds nothing ("'Jenkinsfile' not found").** That branch
has no `Jenkinsfile` at the repository root. This is expected for branches from before Phase 6.

## Reset everything
```bash
cd platform && docker compose down -v     # -v deletes Floci, Artifactory and Jenkins data
```
