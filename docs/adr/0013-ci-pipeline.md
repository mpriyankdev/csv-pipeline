# 0013 — CI pipeline: gates, versioning and publishing

**Status:** Accepted (Phase 6, 2026-12-13)

## Context
ADR 0006 decided *what* CI produces: a tested Lambda zip in Artifactory, which CD (Phase 7) wraps into an
image. This ADR records *how*: when builds run, which checks can stop a release, how versions are chosen,
and what makes a published artifact trustworthy. Constraints: one machine (Jenkins, Artifactory and Floci in
Docker), a public GitHub repository, and Jenkins on `localhost`, which GitHub cannot reach.

## Decisions

### The job is code, and it polls
- `jenkins/casc/jenkins.yaml` defines everything, including the job (Job DSL): a **multibranch pipeline**,
  so every branch with a `Jenkinsfile` gets its own pipeline. Rebuilding the image recreates the job.
- **Polling every 2 minutes**, not a webhook: a webhook would need a tunnel exposing Jenkins to the internet.
- Plain **git** branch source, not the GitHub one: no GitHub API calls, so no anonymous rate limit (60/h).
- The JCasC files live in the image at `/usr/share/jenkins/casc`, **not** under `/var/jenkins_home`. That path
  is a named volume, which Docker fills from the image only once, on creation. Until Phase 6 every config
  change was silently ignored because of this.

### Every dependency comes through Artifactory
- A managed Maven `settings.xml` (config-file-provider) mirrors `*` to `libs-virtual`. Jenkins injects the
  `artifactory` credential at build time, so the file in git holds no password.
- `MVNW_REPOURL` sends the Maven wrapper's own download through Artifactory too.
- Verified with an empty local Maven cache: 779 requests to Artifactory, none straight to Maven Central.

### Pipeline: build once, then independent gates in parallel
`Identify` → `Build + unit tests` → `Quality gates` (in parallel) → `Publish` (main only)

| Gate | Command (a developer runs the same one) | Fails on |
|---|---|---|
| Unit tests + coverage | `./mvnw verify -DskipITs` | a failing test, JaCoCo < 90 % on `domain` |
| Integration tests | `./mvnw failsafe:integration-test failsafe:verify` | a failing `*IT` (Floci via Testcontainers) |
| Infrastructure | `scripts/check-infra.sh` | `tofu fmt`, `validate`, any `tofu test` assertion (ADR 0012) |
| Security | `scripts/security-scan.sh` | Trivy: HIGH/CRITICAL in shipped jars (with a fix available), in IaC, or any secret |

- The integration tests run the failsafe goals on the classes already compiled: nothing is built twice.
- Each gate was **mutation-checked**: one build with a failing IT, `sns:*` in the IAM policy and a planted
  token failed all three gates at once.
- **Testcontainers inside Jenkins:** its containers are siblings on the host's Docker. From inside a container
  Testcontainers guesses `172.17.0.1` (default bridge), which is wrong on `devnet`.
  `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal` (plus `extra_hosts: host-gateway` for Linux hosts) fixes it.

### Security scanning with Trivy
- Installed in the Jenkins image with **pinned version and pinned SHA-256** (0.76.2, a patch release five weeks
  old). Security tools are supply-chain targets themselves.
- Dependencies are scanned in `rootfs` mode on `app/target/lib`, the jars that actually ship. `fs` mode reads
  only manifests and reports nothing for a directory of jars. Positive control: Log4Shell
  (`log4j-core 2.14.1`) is reported CRITICAL.
- `--offline-scan`: without it Trivy resolved POMs directly from Maven Central and got the IP rate-limited
  (HTTP 429, 30 minutes).
- `trivy-secret.yaml` disables the built-in allow rules `markdown`, `tests` and `examples`. With the defaults,
  a token in `docs/runbook.md` or in test code was **not reported**.
- Exceptions are inline on the resource, with a reason and an expiry:
  `#trivy:ignore:AWS-0095:exp:2027-06-30`. The bracket form `[exp:...]` is accepted but **never expires**
  (verified). Current exceptions: KMS-related findings deferred by ADR 0012 (AWS-0095, AWS-0132).
- Every report (JSON, all severities) is archived on the build.

### Versioning
- Version = `0.1.<number of commits on HEAD>` (`RELEASE_LINE` in the `Jenkinsfile`), passed as
  `-Drevision` (Maven CI-friendly versions). Locally the POM default `0.1.0-SNAPSHOT` applies.
- Deterministic (the same commit always gets the same version), increasing on main, readable, and
  independent of Jenkins build numbers (which restart when a job is recreated).
- A shallow clone fails the build: its commit count would be wrong.
- The jar manifest carries `Implementation-Version` and `SCM-Revision` (the commit).
- Other branches build and test as `0.1.0-SNAPSHOT` and publish nothing.

### Publishing (main only, after every gate)
- `scripts/publish-artifact.sh`: one HTTP `PUT` of the zip to `libs-release-local` with `X-Checksum-Sha256`
  (Artifactory rejects bytes that do not match) and the properties `git.sha`, `build.url`, `build.number` as
  matrix parameters (the artifact never exists without them). It then reads the file back and verifies it.
- Not `mvn deploy`: the releasable unit is one zip (ADR 0006). `mvn deploy` would also publish a POM with an
  unresolved `${revision}` (needing the flatten plugin) and the thin jar, which nothing consumes.
- **Immutable releases, two layers:**
  1. The script: version absent → publish; present with the same `git.sha` → "already published", green;
     present with a different `git.sha` → red. One version must never mean two commits.
  2. Artifactory: the deployer has no DELETE permission, so overwrite and delete get 403 even if the script
     is bypassed or two builds race.
- The check compares **commits, not hashes**: builds are not byte-reproducible (jar timestamps), so a rebuild
  of the same commit yields a different SHA-256.

## Alternatives considered
- **Webhook via a tunnel** (smee.io, ngrok): faster than polling, but it exposes Jenkins publicly.
- **Build agents** instead of the controller: correct for production, where a build must not be able to read
  the controller's secrets. On one laptop without agents this is a known, accepted shortcut.
- **SNAPSHOT publishing from feature branches**: nothing consumes them yet; `libs-snapshot-local` is ready.
- **OWASP Dependency-Check** instead of Trivy: slower (NVD download, API key), and it covers neither IaC nor secrets.

## Consequences
- \+ A green `main` build means a tested, scanned and traceable artifact. Phase 7 CD deploys only those.
- \+ From an artifact: properties → build and commit. From a running jar: manifest → commit.
- \+ Every gate is a script a developer can run before pushing.
- − Polling adds up to 2 minutes of latency.
- − A rewritten `main` (force-push) blocks publishing until resolved. That is intended, but it is manual work.
- − Builds run on the controller (see above).
- Future: reproducible builds (`project.build.outputTimestamp`) would make rebuilds byte-identical, so
  "already published" could compare hashes as well.
