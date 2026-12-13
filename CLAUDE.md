# CLAUDE.md

Guidance for Claude Code sessions in this repository.

## What this is
A **learning project**: "Acme Bank csv-pipeline" (Acme Bank is fictional). A Java 25 / Spring Boot 4.2 /
Spring Cloud Function Lambda, packaged as a **container image**, converts partner transaction CSV files
from S3 into pipe-delimited files. It runs on **Floci** (local AWS emulator), is provisioned with **OpenTofu**,
built by **Jenkins** (separate CI and CD pipelines) and stores artifacts in **JFrog Artifactory OSS**.

## How to work with the user
- Act as a senior software architect. **Explain the why** behind each step; the user is here to learn.
- Before each phase starts, explain its plan, then build it, verify it actually runs, and commit.
- Record significant decisions as a new ADR in `docs/adr/` and keep `docs/runbook.md` current.
- Update the phase checklist in `README.md` and the **Status** section below at the end of each phase.

## Start of every session
1. Read `README.md`, `docs/requirements.md`, `docs/adr/*`, `docs/runbook.md`, `spikes/README.md`, `git log`.
2. Start the platform if it isn't running: `cd platform && docker compose up -d`, then check health
   (commands are in the runbook; Artifactory takes ~90 s).

## Decisions already made (don't revisit them)
- Flow: S3 `incoming/*.csv` → SQS (+ DLQ) → Lambda (ADR 0001).
- The Lambda is a container image on `public.ecr.aws/lambda/java:25` (ADR 0002).
- Java 25, Spring Boot 4.2.0, Spring Cloud 2026.0.0. Fall back to Java 21 only if something breaks (ADR 0003).
- Invalid rows are skipped and written to `<name>.rejected.csv` with line number and reasons (ADR 0004).
- Reporting: DynamoDB `file-jobs` table + SNS `file-processing-results` (ADR 0005).
- CI publishes the jar to Artifactory; CD builds the image from that jar and pushes it to ECR (ADR 0006).
- OpenTofu remote state in an S3 bucket on Floci with `use_lockfile` (ADR 0007).
- Source code is hosted on GitHub.

## Environment gotchas (learned the hard way)
- AWS CLI/SDK against Floci: `AWS_ENDPOINT_URL=http://localhost:4566`, keys `test`/`test`, region `us-east-1`.
  Inside Docker containers (Jenkins, Lambda) the endpoint is `http://floci:4566` on network `devnet`.
- Floci ECR: push to `localhost:5100/000000000000/us-east-1/<repo>:<tag>`. The Lambda `ImageUri` is
  `000000000000.dkr.ecr.us-east-1.localhost:4566/<repo>:<tag>`.
- S3 notifications send an `s3:TestEvent`; the handler must ignore it.
- Artifactory 7 requires PostgreSQL. The OSS edition has no REST API for repositories or users:
  repositories are created from `platform/artifactory/repositories.yml`; users only through the UI.
- In Git Bash, set `MSYS_NO_PATHCONV=1` for commands with container paths (`-v /var/run/...`, `/app/...`).
- Secrets live in `platform/.env` (git-ignored). Never commit them.
- Changing `ARTIFACTORY_DB_PASSWORD` after the first start breaks Artifactory (Postgres keeps the old
  password in its volume). Fix: `ALTER USER` (see runbook → Troubleshooting), not `down -v`.
- Artifactory OSS has no JFConnect service; keep `JF_JFCONNECT_ENABLED=false` in docker-compose or
  the web UI hangs on a blank page (the REST API still works, which makes it easy to miss).

## Status
- [x] Phase 0: inception (requirements, ADRs)
- [x] Phase 1: platform + Java 25 container Lambda spike
- [ ] Phase 2: walking skeleton (Spring Cloud Function Lambda, container image, deployed by tofu)
- [ ] Phases 3–10: see `README.md`

Platform setup (done 2026-12-13):
- Artifactory user `jenkins-deployer` + permission `ci-deploy` exist and were verified (deploy 201,
  delete 403 by design). Leftover test files under `_permission-check/` in the libs-* repos.
- GitHub: `origin` = https://github.com/mpriyankdev/csv-pipeline.git, `main` tracks `origin/main`.
  **Public** → Jenkins clones anonymously; no GitHub credential needed. Never commit secrets.
