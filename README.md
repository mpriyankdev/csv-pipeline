# Acme Bank — Transaction File Converter (csv-pipeline)

A learning project that follows a full delivery lifecycle: a Java 25 / Spring Boot 4 Lambda that converts
partner transaction CSV files into the pipe-delimited format of the (fictional) Acme Bank ledger,
running on a local AWS emulator (**Floci**), provisioned with **OpenTofu**, built and deployed by
**Jenkins** with artifacts in **JFrog Artifactory**.

```
S3 incoming/*.csv ─► SQS file-events ─► Lambda csv-converter (container, Java 25, Spring Cloud Function)
                         │                 ├─► S3 processed/*.psv            (valid rows, '|' separated)
                         │ 3 failures      ├─► S3 rejected/*.rejected.csv    (invalid rows + reasons)
                         ▼                 ├─► S3 archive/ or failed/        (the source file afterwards)
                    file-events-dlq ◄──────┤   (unreadable messages at once)
                                           ├─► DynamoDB file-jobs            (status, counts, timings)
                                           ├─► SNS file-processing-results   (one event per file)
                                           └─► CloudWatch logs + metrics ─► alarms ─► SNS ops-alerts
```

## Start here
1. [docs/architecture.md](docs/architecture.md) — the system on one page, with diagrams
2. [docs/requirements.md](docs/requirements.md) — what it must do; [docs/traceability.md](docs/traceability.md) — what proves it
3. [docs/handover.md](docs/handover.md) — making a change, going to real AWS, known limitations, backlog; [docs/aws-rollout-plan.md](docs/aws-rollout-plan.md) — the plan for real AWS
4. [docs/adr](docs/adr) — why each decision was made (16 ADRs)
5. [docs/runbook.md](docs/runbook.md) — setting up, operating and troubleshooting
6. [docs/commands.md](docs/commands.md) — plain commands to inspect everything (AWS CLI, Docker Compose, OpenTofu, Jenkins, Artifactory)

| Folder | What |
|---|---|
| `app/` | Maven project — the Lambda, its tests and its `Dockerfile` |
| `infra/` | OpenTofu: `bootstrap/` (state bucket, ECR), `modules/` (5), `envs/local` (Floci), `envs/aws` (validated, never applied) |
| `jenkins/` | Jenkins image, plugins and JCasC configuration (jobs as code) |
| `Jenkinsfile`, `Jenkinsfile.cd` | CI and CD pipelines |
| `pom.xml` | IDE entry point only: aggregates `app/` so IntelliJ / VS Code / Eclipse open the repo as a Maven project; builds run in `app/` |
| `platform/` | docker compose for Floci + Artifactory + Jenkins |
| `scripts/` | developer loop: `deploy-local.sh`, `smoke-local.sh`, `large-file-local.sh`; used by CI/CD and runnable locally: `check-infra.sh`, `security-scan.sh`, `publish-artifact.sh`, `deploy-release.sh` |
| `docs/` | architecture, requirements, traceability, handover, ADRs, runbook |
| `spikes/` | risk-retiring experiments |

## Quick start
Prerequisites (versions in the [runbook](docs/runbook.md#prerequisites-developer-laptop)): Docker with at least
8 GB RAM, JDK 25, OpenTofu 1.13, AWS CLI v2, git. Then:
```bash
cd platform
cp .env.example .env        # set passwords
docker compose up -d --build
```
| Service | URL |
|---|---|
| Floci AWS API | http://localhost:4566 |
| Floci console | http://localhost:4500 |
| Artifactory | http://localhost:8082 |
| Jenkins | http://localhost:8080 |

Deploy the Lambda and check it works:
```bash
scripts/deploy-local.sh && scripts/smoke-local.sh
```

See [docs/runbook.md](docs/runbook.md) for the step-by-step setup and [docs/adr](docs/adr) for the *why*.

## Delivery phases
- [x] 0 — Inception: requirements, ADRs
- [x] 1 — Platform + spike (Java 25 container Lambda on Floci)
- [x] 2 — Walking skeleton (Spring Cloud Function Lambda deployed by tofu)
- [x] 3 — Domain logic (TDD)
- [x] 4 — AWS adapters + Testcontainers integration tests
- [x] 5 — Full infrastructure (modules, remote state, IAM, DLQ)
- [x] 6 — CI pipeline → Artifactory
- [x] 7 — CD pipeline → ECR + tofu + smoke test (image scan, automatic rollback)
- [x] 8 — Observability & reporting (JSON logs, job metrics, alarms)
- [x] 9 — Hardening (1 GB files, poison messages straight to the DLQ, JVM settings, base image check)
- [x] 10 — Handover docs (architecture, traceability, handover; verified from a fresh clone)
