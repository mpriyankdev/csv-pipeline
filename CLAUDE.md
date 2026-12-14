# CLAUDE.md

Guidance for Claude Code sessions in this repository.

## What this is
A **learning project**: "Acme Bank csv-pipeline" (Acme Bank is fictional). A Java 25 / Spring Boot 4.2 /
Spring Cloud Function Lambda, packaged as a **container image**, converts partner transaction CSV files
from S3 into pipe-delimited files. It runs on **Floci** (local AWS emulator), is provisioned with **OpenTofu**,
built by **Jenkins** (separate CI and CD pipelines) and stores artifacts in **JFrog Artifactory OSS**.

## How to work with the user
- Act as a senior software architect. **Explain the why** behind each step; the user is here to learn.
- Before each phase starts, explain its plan, then build it and verify it actually runs.
- **The user makes all commits and pushes.** Never run `git commit`/`git push`; at each commit point,
  list the files, a suggested message and the checks done (no secrets: the repo is public).
- Record significant decisions as a new ADR in `docs/adr/` and keep `docs/runbook.md` current.
- Update the phase checklist in `README.md` and the **Status** section below at the end of each phase.

## Start of every session
1. Read `README.md`, `docs/architecture.md`, `docs/handover.md`, `docs/requirements.md`, `docs/adr/*`, `docs/runbook.md`,
   `spikes/README.md`, `git log`.
2. Start the platform if it isn't running: `cd platform && docker compose up -d`, then check health
   (commands are in the runbook; Artifactory takes ~90 s).

## Decisions already made (don't revisit them)
- Flow: S3 `incoming/*.csv` → SQS (+ DLQ) → Lambda (ADR 0001).
- The Lambda is a container image on `public.ecr.aws/lambda/java:25` (ADR 0002).
- Packaging: thin jar + `lib/` zip, base image pinned by digest, unique tag `<git-sha>[-dirty]-<utc>` per
  build, never `latest`; webflux/Netty and apache5-client excluded (ADR 0008).
- Java 25, Spring Boot 4.2.0, Spring Cloud 2026.0.0. Fall back to Java 21 only if something breaks (ADR 0003).
- Invalid rows are skipped and written to `<name>.rejected.csv` with line number and reasons (ADR 0004).
- CSV: FastCSV, strict UTF-8, header any order, no trimming, all-invalid/header-only = FAILED, rejected file
  has `line_number,reasons` first, duplicate ids tracked as 64-bit hashes (ADR 0009). Golden files in
  `app/src/test/resources/golden/` define the format; the smoke test compares against them.
- Reporting: DynamoDB `file-jobs` table + SNS `file-processing-results` (ADR 0005).
- Lifecycle (ADR 0010): claim (conditional put, lease = timeout + 30 s) -> convert -> conditional copy to
  archive/ or failed/ -> commit outputs -> complete (fenced by attempt) -> notify -> conditional delete.
  Every operation on the source is ETag-conditional. Reprocessing identical bytes = runbook procedure
  (delete job item, copy back), never an upload flag. Outputs stream via multipart upload (ADR 0011).
- Ports `JobStore` / `ObjectStore` / `ResultPublisher` in `pipeline`, adapters in `aws` (only package allowed
  to use the AWS SDK, ArchUnit). Each port has a contract test run against the in-memory fake AND Floci.
- CI publishes the jar to Artifactory; CD builds the image from that jar and pushes it to ECR (ADR 0006).
- OpenTofu remote state in an S3 bucket on Floci with `use_lockfile` (ADR 0007): `local-acme-tfstate`,
  created by `infra/bootstrap` (local state); no endpoint in `backend.tf` (comes from `AWS_ENDPOINT_URL`).
- Infra = 4 modules by responsibility (ADR 0012); `envs/local` holds everything Floci-specific, `envs/aws` is
  never applied but validated/tested. Security baseline and the exact IAM action list are `tofu test`
  assertions (mocked provider): a new permission changes the test. Renames/moves need `moved` blocks.
- CI (ADR 0013): multibranch job defined by Job DSL in JCasC, polls GitHub every 2 min (git source, no
  webhook). Maven only through Artifactory `libs-virtual`. Gates: unit+JaCoCo, ITs, `scripts/check-infra.sh`,
  `scripts/security-scan.sh` (Trivy); CI calls scripts a developer can run too. Version `0.1.<commit count>`
  via `-Drevision` (POM default `0.1.0-SNAPSHOT`); only `main` publishes, with `scripts/publish-artifact.sh`
  (one PUT, SHA-256 header, `git.sha`/`build.url` properties). Same commit -> "already published";
  different commit -> fail. Never delete releases.
- CD (ADR 0014): job `csv-pipeline-cd` (`Jenkinsfile.cd`, param `VERSION`), started by CI after a *fresh*
  publish only. `scripts/deploy-release.sh`: tooling from `main`, payload (Dockerfile, infra, smoke test) from
  the release's `git.sha` via `git archive`; sha256 verified; new tofu variables only as `TF_VAR_*` (old
  releases must stay deployable). Lambda tags `app.version`/`app.git-sha` say what runs. Trivy image gate
  before push: fixable CRITICAL blocks, HIGH -> UNSTABLE, rollbacks report only. Smoke fail (exit 3) ->
  automatic rollback to the previous *release* (never to a SNAPSHOT). No `dnf upgrade`: bump the base digest.
- Observability (ADR 0015): JSON logs switched on by the Lambda env (`LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`),
  plain text in tests. Metrics via `PutMetricData` (not EMF: Floci ignores EMF), best effort, once per finished
  file, zeros sent, single dimension `FunctionName`. The only IAM `"*"` resource is `cloudwatch:PutMetricData`
  with a `cloudwatch:namespace` condition equal to `METRICS_NAMESPACE`. Alarms live in module
  `operations-alarms`, notify on ALARM and OK; subscribers per env (local SQS `ops-alerts`, AWS `alert_emails`).
- Hardening (ADR 0016): duplicate table grows at 3/4 full; function 2048 MB / 180 s (tofu test). Unreadable SQS
  bodies (`UnreadableMessageException`) go straight to the DLQ via the `DeadLetters` port with `poisonReason`;
  everything else is retried. IAM `sqs:SendMessage` on the DLQ only. Dockerfile `JAVA_TOOL_OPTIONS=
  -XX:+TieredCompilation` (full JIT, not Lambda's C1-only default); smoke step 6 checks the logged JVM settings.
  Base digest only bumped when it brings fixes (runbook: base image check).
- Source code is hosted on GitHub.

## Environment gotchas (learned the hard way)
- AWS CLI/SDK against Floci: `AWS_ENDPOINT_URL=http://localhost:4566`, keys `test`/`test`, region `us-east-1`.
  Inside Docker containers (Jenkins, Lambda) the endpoint is `http://floci:4566` on network `devnet`.
- Floci ECR runs with `FLOCI_SERVICES_ECR_URI_STYLE=path`: push, pull and Lambda `ImageUri` all use
  `localhost:4566/000000000000/us-east-1/<repo>:<tag>`. The `*.dkr.ecr.*.localhost` form cannot be pulled
  on Docker 29+ (treated as HTTPS). Floci prefers local images: delete local copies when testing pulls.
- S3 notifications send an `s3:TestEvent`; the handler must ignore it.
- Artifactory 7 requires PostgreSQL. The OSS edition has no REST API for repositories or users:
  repositories are created from `platform/artifactory/repositories.yml`; users only through the UI.
- In Git Bash, set `MSYS_NO_PATHCONV=1` for commands with container paths (`-v /var/run/...`, `/app/...`,
  `/aws/lambda/...`), but NOT for host paths passed to Windows tools (`tofu -chdir=/c/...` then breaks).
- Packaged builds need `mvn clean verify`: `copy-dependencies` never removes stale jars from `target/lib`.
- FastCSV 4.4 accepts unclosed quotes by default and its `allowExtraFields` is deprecated: keep the
  explicit `extraFieldStrategy(IGNORE)` / `allowUnclosedQuote(false)` settings.
- Do not script edits (Java OR docs) through Python string literals: backslash escapes get mangled
  (`\r` became a real CR, `\` + newline vanished). Use the editor, and verify the file as committed.
- Libraries close the streams they write to (Jackson's AUTO_CLOSE_TARGET): `Upload.stream().close()` must
  never abort an upload. A fake that differs from the real adapter hides bugs: extend the contract tests.
- `mvn verify` needs Docker (Testcontainers starts Floci for `*IT`); `-DskipITs` without it.
- Floci's web console is its own container (`floci-aws-ui`, binds host port 4500 from `FLOCI_SERVICES_UI_PORT`).
  Never publish 4500 on the `floci` service too: the console then fails with "port is already allocated".
- Floci emits no Lambda REPORT lines: use `docker stats` on the `floci-aws-csv-converter-*` container.
- Floci enforces neither IAM nor resource policies (bucket/queue policies): only `tofu test` checks them.
- Windows `aws.exe` prints CRLF: in bash loops over `--output text`, pipe through `tr -d '\r'`.
- `tofu test` mocks: give computed ARNs realistic `mock_resource` defaults, or the provider rejects them.
- Every `tofu` command (also `init`, for the S3 backend) needs the Floci env vars (`test`/`test`, endpoint).
- Secrets live in `platform/.env` (git-ignored). Never commit them.
- Changing `ARTIFACTORY_DB_PASSWORD` after the first start breaks Artifactory (Postgres keeps the old
  password in its volume). Fix: `ALTER USER` (see runbook → Troubleshooting), not `down -v`.
- Artifactory OSS has no JFConnect service; keep `JF_JFCONNECT_ENABLED=false` in docker-compose or
  the web UI hangs on a blank page (the REST API still works, which makes it easy to miss).
- Never COPY config into a path under a named volume (`/var/jenkins_home`): Docker fills a volume from the
  image only once, so later changes silently never arrive. JCasC lives in `/usr/share/jenkins/casc`.
- Testcontainers inside Jenkins needs `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal` (set in compose);
  otherwise it guesses `172.17.0.1` and cannot reach its own containers.
- Trivy: scan built jars with `rootfs` (`fs` sees no jars); always `--offline-scan` on fs/rootfs (otherwise it
  resolves POMs from Maven Central -> HTTP 429, IP blocked 30 min); secret scanning skips *.md, tests and
  examples unless `trivy-secret.yaml` is used; inline ignore expiry is `#trivy:ignore:ID:exp:YYYY-MM-DD`
  (the `[exp:...]` form never expires).
- Builds are not byte-reproducible (jar timestamps): compare commits, not hashes, across rebuilds.
- A job newly added to `jenkins.yaml` can be missing after the first restart (Job DSL races the job loader):
  reload JCasC once. Query jobs only after "fully up and running" plus a few seconds.
- In Jenkins, `docker push/login` use `localhost:4566` (host daemon via the socket), `aws`/`tofu` use `floci:4566`.
- The AWS CLI prints `None` for a missing tag/value: normalise it before using it.
- A broken deployment burns SQS retries of in-flight messages; after rollback tests, check `file-events-dlq`.
- Logback is initialised once per JVM by the first cached Spring test context: a second `@SpringBootTest` with
  other `logging.*` properties silently keeps the old setup (order-dependent tests). Test log formats on Spring
  Boot's `StructuredLogEncoder` with a private `LoggerContext` instead.
- AWS SDK 2.60 CloudWatch speaks Smithy RPCv2 CBOR (not Query); Floci supports it. Floci evaluates alarms
  (~1 min) and notifies SNS, produces `AWS/SQS` metrics but no `AWS/Lambda` metrics.
- Only `*.auto.tfvars` is git-ignored: personal values (alert emails) go there, never in a plain `*.tfvars`.
- SQS `start-message-move-task` needs `--destination-arn` for messages that were put in the DLQ by hand
  (otherwise "COMPLETED", 0 moved).
- Waiting for an alarm in a smoke test: read its state BEFORE causing the event, and only count notifications
  whose `StateChangeTime` is after the run started (the queue keeps old ones).
- Long local runs that stall with ~0 CPU: probably the laptop sleeping; rerun before debugging.
- Test CD changes with a temporary copy of `csv-pipeline-cd` (remote -> `git://git-wip/...`) and the WIP CI job
  with `RELEASE_LINE='0.0'` + `CD_JOB` pointed at it. `0.0.24`/`0.0.25` in Artifactory are such tests (0.0.25 is
  deliberately broken; `latest` never picks 0.0.x while 0.1.x exists).
- The Lambda Java bootstrap adds `-XX:TieredStopAtLevel=1` + `-XX:AOTCache=/var/lang/app.aot` only when
  `AWS_LAMBDA_INITIALIZATION_TYPE=on-demand` (AWS sets it, Floci does not: `envs/local` sets it now). An explicit
  tiered flag in `JAVA_TOOL_OPTIONS` drops only the C1 default; `AWS_LAMBDA_JAVA_TOOL_OPTIONS` drops ALL defaults,
  heap and GC included. Check real flags with the image's runtime emulator + `jcmd <pid> VM.flags`.
- Our jars are loaded by the Lambda runtime's own class loader (runtime classpath = 4 AWS jars): no AOT cache or
  AppCDS of our classes with the standard entrypoint.
- Floci does not enforce the Lambda timeout (no "Task timed out"; lease + redelivery end it), and a JVM that runs
  out of memory there can die without any log line: watch `docker stats` and the job record.
- Measure worst cases with `ROW_STYLE=narrow scripts/large-file-local.sh 1024` (17.6 M rows), not only wide rows.
- Smoke/queue checks: read up to 10 messages per receive and count in-flight ones too; leftover messages from
  other runs otherwise hide yours or make counts drift.
- Test pipeline changes before the user pushes: a throwaway multibranch job on a scratch clone served by a
  temporary `git daemon` container on `devnet`. On `main` it really publishes, so use another release line
  (`0.0`) or the user's next version gets taken.

## Status
- [x] Phase 0: inception (requirements, ADRs)
- [x] Phase 1: platform + Java 25 container Lambda spike
- [x] Phase 2: walking skeleton: `scripts/deploy-local.sh` + `scripts/smoke-local.sh` (pass-through copy)
- [x] Phase 3: domain logic (TDD): `domain/` package (no Spring/AWS, ArchUnit-enforced, JaCoCo >= 90 %),
  `ConvertingFileProcessor` (outputs via /tmp for now)
- [x] Phase 4: job lifecycle (ADR 0010), streaming multipart (ADR 0011), DynamoDB/SNS/lifecycle infra,
  contract tests (fake + Floci), crash-at-every-step tests, extended smoke test, 200 MB check
- [x] Phase 5: remote state (ADR 0007, lock verified), 4 modules via `moved` (0/0/0 plan), security baseline +
  17 `tofu test` runs (ADR 0012), `envs/aws`, destroy + rebuild from scratch verified
- [x] Phase 6: CI (ADR 0013): job as code, Maven via Artifactory, parallel gates (ITs in Jenkins, tofu checks,
  Trivy), each gate mutation-checked; `main` published `0.1.21` from GitHub end to end (build #3)
- [x] Phase 7: CD (ADR 0014): push -> CI `0.1.24` -> CD deploy + smoke without clicks; refusals, image gate
  and automatic rollback each proven by breaking them; real CD of `0.1.25` UNSTABLE (30 fixable HIGH in the
  AWS base image, none in our jars) until the base digest is bumped
- [x] Phase 8: observability (ADR 0015): ECS JSON logs with jobId/objectKey/attempt/messageId + service.version;
  `JobMetrics` port -> PutMetricData (5 metrics, contract-tested on Floci); `operations-alarms` module (DLQ,
  Lambda errors, FilesFailed -> `ops-alerts`); smoke step 4 proves metric -> alarm -> notification; DLQ redrive
  procedure tested
- [x] Phase 9: hardening (ADR 0016): narrow 1 GB file (17.6 M rows) in ~40 s at 2048 MB after the duplicate-table
  load-factor fix; poison messages to the DLQ in ~2 s (smoke step 5); full tiered JIT (95 s -> 40 s, +0.4 s cold
  start, smoke step 6); base digest 2026-12-14 checked: same 30 HIGH, not bumped; `0.1.33` deployed by CD
- [x] Phase 10: handover docs: `docs/architecture.md` (diagrams), `docs/traceability.md` (FR/NFR -> code -> proof, gaps
  listed), `docs/handover.md` (change loop, real-AWS checklist, limitations, backlog); README "Start here"; every
  cited path, class, test and tofu run checked against tracked files; fresh GitHub clone builds and passes all checks

Platform setup (done 2026-12-13):
- Artifactory user `jenkins-deployer` + permission `ci-deploy` exist and were verified (deploy 201,
  delete 403 by design). Leftover test files under `_permission-check/` in the libs-* repos, and the
  Phase 6 test release `com/acmebank/csv-converter/0.0.21/` in `libs-release-local` (admin can delete in UI).
- GitHub: `origin` = https://github.com/mpriyankdev/csv-pipeline.git, `main` tracks `origin/main`.
  **Public** → Jenkins clones anonymously; no GitHub credential needed. Never commit secrets.
