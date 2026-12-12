# 0002 — Lambda packaged as a container image

**Status:** Accepted

## Context
Lambda accepts a zip/jar or an OCI container image (≤ 10 GB). We want Java 25 and control over the runtime.

## Decision
Package as a container image based on `public.ecr.aws/lambda/java:25` (Amazon Corretto 25), pushed
to ECR, function `package_type = "Image"`.

## Consequences
- + Same image runs locally, in Floci, and in AWS; no dependency on a managed zip runtime version.
- + Room for JVM tuning (e.g. CDS archive) inside the image.
- − Image must be pushed to ECR in the target account/region before deploy.
- Floci specifics (verified in the spike): Floci's ECR is backed by a `registry:2` container;
  images are pushed to `localhost:5100/000000000000/<region>/<repo>:<tag>` and the function
  references `000000000000.dkr.ecr.<region>.localhost:4566/<repo>:<tag>`.
  The registry port is pinned with `FLOCI_SERVICES_ECR_REGISTRY_BASE_PORT`.
