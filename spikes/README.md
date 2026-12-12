# Spikes

Throw-away experiments that retire a technical risk. Kept for the record, never deployed.

## hello-lambda (Phase 1, 2026-12-12) — PASSED
Question: can Floci 2.6.0 run a **Java 25 container-image Lambda** triggered by **S3 → SQS**,
and can that Lambda call back into Floci?

Result: yes, end to end in ~3 s.
```
S3 put incoming/t.csv → S3 notification → SQS → event source mapping
  → Lambda container (public.ecr.aws/lambda/java:25, Corretto 25.0.5) → S3 put to another bucket
```

Learnings fed into ADRs:
- Push images to Floci ECR via its backing registry: `localhost:5100/000000000000/us-east-1/<repo>:<tag>`;
  the function references `000000000000.dkr.ecr.us-east-1.localhost:4566/<repo>:<tag>`.
  (`docker push 000000000000.dkr.ecr...localhost:4566/...` fails: Docker only allows plain HTTP
  for `localhost`, not `*.localhost`.)
- S3 sends an `s3:TestEvent` message when a notification is configured → handler must ignore it.
- Lambda containers join Floci's Docker network, so `http://floci:4566` works from inside them.

Reproduce: see the commands in the Phase 1 section of `docs/runbook.md`.
