# 0007 — OpenTofu remote state in S3 (on Floci locally)

**Status:** Accepted

## Decision
State lives in an S3 backend (`<env>-acme-tfstate` bucket) with native S3 locking
(`use_lockfile = true`). A tiny `infra/bootstrap` stack with local state creates the bucket once.

## Consequences
- + Jenkins and the developer share one state; no `terraform.tfstate` on laptops.
- + Same pattern works unchanged on real AWS.
- − Bootstrap is a one-time manual step (documented in the runbook).
