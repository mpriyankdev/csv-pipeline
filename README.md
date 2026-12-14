# Acme Bank — Transaction File Converter (csv-pipeline)

A learning project that follows a full delivery lifecycle: a Java 25 / Spring Boot 4 Lambda that converts
partner transaction CSV files into the pipe-delimited format of the (fictional) Acme Bank ledger,
running on a local AWS emulator (**Floci**), provisioned with **OpenTofu**, built and deployed by
**Jenkins** with artifacts in **JFrog Artifactory**.

```
S3 incoming/*.csv ─► SQS ─► Lambda (container, Java 25, Spring Cloud Function)
                              ├─► S3 processed/*.psv          (valid rows, '|' separated)
                              ├─► S3 rejected/*.rejected.csv  (invalid rows + reasons)
                              ├─► DynamoDB file-jobs          (status, counts, timings)
                              └─► SNS file-processing-results (one event per file)
```

| Folder | What |
|---|---|
| `app/` | Maven project — the Lambda |
| `infra/` | OpenTofu: `bootstrap/`, `modules/`, `envs/{local,aws}` |
| `jenkins/` | Jenkins image, JCasC config, `Jenkinsfile.ci`, `Jenkinsfile.cd` |
| `platform/` | docker compose for Floci + Artifactory + Jenkins |
| `docs/` | requirements, ADRs, runbook |
| `spikes/` | risk-retiring experiments |
| `scripts/` | `deploy-local.sh`, `smoke-local.sh` |

## Quick start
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
- [ ] 10 — Handover docs
