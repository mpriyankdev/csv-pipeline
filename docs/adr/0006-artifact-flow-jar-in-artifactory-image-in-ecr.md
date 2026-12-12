# 0006 — Jar in Artifactory, image built at deploy time into ECR

**Status:** Accepted

## Context
Artifactory **OSS** stores Maven/Generic artifacts but not Docker images (Docker needs JCR/Pro).
Lambda images must live in ECR of the target account/region anyway.

## Decision
- **CI** builds and tests, then publishes the versioned application jar + its runtime libs
  (`csv-converter-<version>-lambda.zip`) and a SHA-256 to Artifactory (`libs-release-local`).
- **CD** downloads that exact artifact, verifies the checksum, builds the image with a Dockerfile
  whose base image is **pinned by digest**, pushes it to the target ECR, and runs `tofu apply`
  with the image digest.

## Consequences
- + Build once: code is compiled and tested once; CD only wraps it, deterministically.
- + Artifactory is the single source of truth for releasable versions.
- − Image bytes are produced in CD, so the image digest differs per environment; traceability is
  kept via image labels (`version`, `git.sha`, `artifact.sha256`).
- Alternative if Artifactory Pro/JCR becomes available: push the image in CI and promote it.
