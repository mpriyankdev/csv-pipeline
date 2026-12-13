# 0007 — OpenTofu remote state in S3 (on Floci locally)

**Status:** Accepted; implemented and verified in Phase 5 (2026-12-13)

## Decision
State lives in an S3 backend (`<env>-acme-tfstate` bucket) with native S3 locking
(`use_lockfile = true`). A tiny `infra/bootstrap` stack with local state creates the bucket once.

## Implementation (Phase 5)
- Bucket `local-acme-tfstate`, created by `infra/bootstrap`, with:
  - **versioning**: every apply is a new version; old versions expire after 90 days
  - SSE-S3 encryption
  - all public-access blocks
  - a TLS-only bucket policy
  - `prevent_destroy`: deleting a state bucket orphans every resource it tracks
- `infra/envs/local/backend.tf`: key `envs/local/terraform.tfstate`.
  - **No endpoint in the file.** The S3 backend takes it from the environment (`AWS_ENDPOINT_URL` or
    `AWS_ENDPOINT_URL_S3`), so the same file works from the laptop (`localhost:4566`) and from Jenkins
    (`floci:4566`).
  - The Floci-only settings (path-style, skipped account checks) stay in that env's backend file.
- `infra/envs/aws/backend.tf`: bucket `dev-acme-tfstate`, no Floci settings.
- Migration: `tofu init -migrate-state`. Afterwards a plan showed no changes, the local state files were
  deleted, and `scripts/deploy-local.sh` refuses to run if one reappears.

## Verified on Floci
- **Locking.** The lock is a `<key>.tflock` object written with `If-None-Match: *`. Floci honours that
  condition: a second conditional put gets `PreconditionFailed`. End to end: while an `apply` waited for
  approval, the `.tflock` object existed and a second `plan` failed with "Error acquiring the state lock".
  The lock disappeared when the apply ended.
- **Versioning.** Each apply adds a version (13 after the Phase 5 refactor).
- **Fresh machine.** With `.terraform/` deleted, `init` and `apply` find the remote state and change only what
  should change.
- Floci does **not** enforce the bucket policy; the TLS-only rule is checked by tests instead (ADR 0012).

## Consequences
- \+ Jenkins and the developer share one state; no `terraform.tfstate` on laptops.
- \+ Same pattern works unchanged on real AWS.
- \+ A bad apply or migration is recoverable from an earlier state version (runbook).
- − Bootstrap is a one-time manual step (documented in the runbook); its own state stays local.
- − `docker compose down -v` deletes Floci's data, state bucket included. That is fine locally: the bootstrap
  recreates the bucket, and the deploy then recreates everything.
