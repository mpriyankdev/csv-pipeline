# 0014 — CD pipeline: deploying releases, image gate and rollback

**Status:** Accepted (Phase 7, 2026-12-14)

## Context
ADR 0006 decided that CD turns a CI release (a zip in Artifactory) into an image in ECR and deploys it. ADR 0013
made releases immutable and traceable. Still open: how a release is deployed, how to know what is running,
what may block a deployment, and what happens when a deployed release does not work. Until Phase 7 the function
ran a laptop build (`bc38f7a…`) that no CI build could account for.

## Decisions

### A release is deployed with the code it was built from
`scripts/deploy-release.sh <version|latest>`:
1. resolves the release in `libs-release-local` (`latest` = highest `MAJOR.MINOR.PATCH`; snapshots refused)
2. reads `git.sha`; a release without it was not published by CI and is refused
3. downloads the zip and verifies its SHA-256 against Artifactory
4. extracts **the release's own commit** read-only with `git archive <git.sha>`
5. builds the image (ADR 0008 tag `<sha>-<utc>`, labels: version, commit, zip checksum)
6. scans it, then pushes it to ECR
7. applies **that commit's** `infra/envs/local`
8. runs **that commit's** smoke test and golden files

The **tooling** (the pipeline, the script) comes from `main`; the **payload** (Dockerfile, infrastructure,
smoke test) from the release. So a rollback restores configuration as well as code. Verified: a broken
release with a wrong table name was rolled back, and `JOBS_TABLE` returned to `file-jobs`. Rolling back only
the image would have left the bug in place.

Variables reach OpenTofu as `TF_VAR_*`. A release older than a variable ignores it, where `-var` would be an
error, so every old release stays deployable.

### The running function says what it is
Lambda tags `app.version` and `app.git-sha`, set by OpenTofu (`tofu test` asserts them in both environments).
`deploy-local.sh` tags its builds honestly: `0.1.0-SNAPSHOT` and `<sha>[-dirty]`, where `-dirty` now covers
`app/` and `infra/`. CD reads the tag to know what to roll back to.

### Pipeline
- Job `csv-pipeline-cd` (Job DSL): `Jenkinsfile.cd` from `main`, parameter `VERSION` (default `latest`),
  one deployment at a time. The tofu state lock is the backstop.
- CI starts it after a **fresh** publish only (`publish-status`); a rebuild of a published commit does not
  redeploy. It is fire-and-forget (`wait: false`): CI and CD have separate results.
- Manual runs deploy any release, for example an older one to roll back by hand.
- Inside Jenkins, `aws` and `tofu` talk to `floci:4566`, while `docker push` goes to `localhost:4566`. Docker
  commands run on the **host's** daemon (mounted socket), which reaches Floci there. Floci reports the ECR
  address as `localhost:4566/…` to every caller.

### Image gate (Trivy, before the push)
- A fixable **CRITICAL** finding blocks the deployment: the image never reaches ECR (`IMAGE_GATE_SEVERITY`).
- Fixable **HIGH** findings make the build **UNSTABLE**, and the report is archived.
- Rollbacks report and never block (`IMAGE_SCAN_GATE=report`): a newer CVE in an old image must not stop the
  restore of a working service.
- CD sets `IMAGE_SCAN=required`. On a laptop without Trivy the scan is skipped with a warning.

Why not block HIGH: the first scan found 30 HIGH and 24 MEDIUM findings, all fixable and all in the
**base image's OS packages** (glibc, krb5, sqlite…); our jars had none (CI already gates them). Even the
newest upstream `lambda/java:25` (rebuilt 2026-12-13) carried the same packages. A HIGH gate would block every
deployment, including urgent fixes, until AWS ships a patched image.

Why not `dnf upgrade` in the Dockerfile: images would depend on the build date (a rebuilt rollback image would
differ), and glibc would change underneath AWS's tested runtime. The fix is a digest bump in `app/Dockerfile`
when AWS publishes patched packages. The yellow build is the reminder.

### Rollback
If the smoke test fails (exit 3), CD redeploys the previous release (`app.version` tag) with its own image,
infrastructure and smoke test, then fails the build: `0.0.25 (was 0.1.24) - smoke FAILED, rolled back to 0.1.24`.
- There is no automatic rollback when the previous version is not a release (a laptop SNAPSHOT, no tag) or is
  the same version. CD stops with an instruction instead of guessing.
- A failure **before** the apply leaves the running release untouched, and the build says so. A failed apply
  may have changed something, and the build says that too.

### Outcomes
| Result | Meaning |
|---|---|
| SUCCESS | deployed, smoke test passed, image without fixable HIGH/CRITICAL |
| UNSTABLE | deployed and working, but fixable HIGH findings (today: always, base image) |
| FAILURE | refused, blocked, apply failed, or smoke test failed (then rolled back where possible) |

## Verified (2026-12-14)
- Push → CI publishes `0.1.24` → CD deploys it, without a click.
- A CI rebuild does not redeploy.
- Refused: a snapshot, an unknown version, a tampered download (checksum mismatch).
- Gate raised to HIGH: "not pushed, nothing deployed" (ECR unchanged).
- A broken release (passes every CI gate) is rolled back automatically. Over a laptop SNAPSHOT: no rollback,
  with a clear message.

## Consequences
- \+ Only releases that passed CI reach the environment. Each deployment proves itself with a smoke test.
- \+ "What is running?" is one command, and it leads back to the commit and the CI build.
- \+ The same script deploys from a laptop and from Jenkins.
- − A broken deployment **uses up the SQS retries of every message in flight**. Observed: a smoke file used
  2 of its 3 attempts on two quick broken deployments; the third, on the restored release, succeeded. Several
  broken deployments in a row could push healthy files to the DLQ. The rollback limits this, and the DLQ redrive
  procedure covers the rest.
- − A deployment takes about 1 minute, a failed one with rollback about 3–4 (the smoke test waits up to 90 s).
- − CD is UNSTABLE until the base image is patched upstream.
- Jenkins: a job **added** to `jenkins.yaml` can be missing after the first start (Job DSL writes it before
  Jenkins loads its job list). Reloading the configuration once fixes it; later restarts load it normally.
