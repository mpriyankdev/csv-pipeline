# 0008 — Lambda packaging: thin jar + lib, pinned base image, unique image tags

**Status:** Accepted (Phase 2, 2026-12-13)

## Context
ADR 0002 makes the Lambda a container image and ADR 0006 has CI publish a zip that CD wraps into
that image. Still open: what the zip contains, how the image is built from it, and how an image
version is identified so that a deploy really changes the running code.

## Decisions

### 1. Thin jar + `lib/`, not a Spring Boot fat jar
`csv-converter-<version>-lambda.zip` contains `lib/csv-converter-<version>.jar` and every runtime
dependency as `lib/*.jar`. The Dockerfile extracts it into `/var/task` with the JDK's `jar` tool (the
base image has no `unzip`). The Lambda handler is Spring Cloud Function's `FunctionInvoker`, and
`MAIN_CLASS` tells it which Spring Boot class to start.

*Why:* the Lambda Java runtime builds the classpath itself from `/var/task` and `/var/task/lib/*.jar`,
and it never runs Spring Boot's nested-jar launcher. With a fat jar we would need a different handler
class or a custom launcher.

### 2. Trimmed dependencies
- `spring-cloud-function-adapter-aws` pulls in `spring-boot-starter-webflux` and the whole Netty stack,
  including native QUIC libraries for 5 operating systems. We exclude it, because it is only needed to
  run a Spring *web* app behind API Gateway.
- AWS SDK 2.60's default HTTP client is `apache5-client`. We exclude it and the older `apache-client`,
  and use `url-connection-client` instead: fewer classes to load at cold start.

Result: 23.5 MB, 73 jars. Spring starts in about 1.5 s and a warm invocation takes 7 ms
(Lambda runtime emulator, 2026-12-13).

### 3. Base image pinned by digest
`FROM public.ecr.aws/lambda/java:25@sha256:…`. A tag can be re-pointed upstream at any time; a digest
cannot. An upgrade is then a deliberate, reviewed commit, not something that happens unnoticed.

### 4. One unique, immutable tag per build: `<git-sha>[-dirty]-<utc-timestamp>`
The ECR repository uses `image_tag_mutability = IMMUTABLE`, and `tofu` refuses the tag `latest`.

*Why:*
- `image_uri` is what tells OpenTofu that the function must be updated. A reused tag means
  "No changes", so the Lambda silently keeps running the old code.
- An immutable tag always refers to the same bytes, so a rollback is "deploy the previous tag".
- `-dirty` marks local builds made from uncommitted changes, which keeps traceability honest.

The image also carries OCI labels `org.opencontainers.image.version`, `org.opencontainers.image.revision`
(the git SHA) and `com.acmebank.artifact.sha256` (the checksum of the zip), for NFR6.

## Consequences
- \+ The CI artifact is exactly what runs: CD copies it into the image and compiles nothing.
- \+ Smaller image and faster cold start than with the default dependency set.
- − Spring Cloud Function upgrades must be checked for new transitive dependencies
  (`./mvnw dependency:tree -Dscope=runtime`).
- − `copy-dependencies` never deletes stale jars from `target/lib`, so packaged builds must run
  `mvn clean verify` (the deploy script and CI do).
