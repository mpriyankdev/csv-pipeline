# Runbook

## Prerequisites (developer laptop)
| Tool | Version used | Check |
|---|---|---|
| Docker Desktop | 29.x, ≥ 8 GB RAM allocated (16 GB here) | `docker info` |
| JDK | 25 | `java -version` |
| Maven | 3.9.x (the project ships a wrapper) | `mvn -v` |
| OpenTofu | 1.13.x | `tofu version` |
| AWS CLI | v2 | `aws --version` |
| git | any | |

> Keep the repo **outside OneDrive** (e.g. `C:\dev\csv-pipeline`): syncing `target/`, `.terraform/`
> and state files causes locks and corruption.

## Phase 1 — Start the platform
```bash
cd platform
cp .env.example .env            # then set real passwords
docker compose up -d --build    # first build of the Jenkins image takes a few minutes
```
Wait until healthy:
```bash
curl -s localhost:4566/_floci/health | head -c 30      # {"status":"UP"...
curl -s localhost:8082/artifactory/api/system/ping      # OK   (~90 s on first boot)
curl -s -o /dev/null -w '%{http_code}\n' localhost:8080/login   # 200
```

| Container | Purpose | Port(s) |
|---|---|---|
| `floci` | AWS emulator | 4566 API, 4500 console |
| `floci-aws-ecr-registry` | started *by Floci*: backing registry for ECR | 5100 |
| `floci-aws-<fn>-*` | started *by Floci*: one per warm Lambda | – |
| `artifactory` + `artifactory-db` | Maven repository (Artifactory 7 requires PostgreSQL) | 8082 UI/API, 8081 |
| `jenkins` | CI/CD, configured by `jenkins/casc/jenkins.yaml` | 8080 |

### Artifactory one-time setup
1. Repositories (declarative, idempotent — Artifactory OSS has no repository REST API, but accepts YAML config):
   ```bash
   curl -u admin:password -X PATCH -H 'Content-Type: application/yaml' \
        http://localhost:8082/artifactory/api/system/configuration -T platform/artifactory/repositories.yml
   ```
2. **Manual (UI-only in OSS):** open http://localhost:8082, log in `admin` / `password`,
   set a new admin password when prompted, then
   - *Administration → User Management → Users → New User*: `jenkins-deployer`,
     password = `ARTIFACTORY_PASSWORD` from `platform/.env`.
   - *Administration → User Management → Permissions → New Permission* `ci-deploy`:
     repositories `libs-release-local`, `libs-snapshot-local`, `maven-central-remote`;
     user `jenkins-deployer` with **Read, Annotate, Deploy/Cache**.
3. Verify:
   ```bash
   curl -u jenkins-deployer:<password> http://localhost:8082/artifactory/api/repositories
   ```

### Jenkins
http://localhost:8080 — user `admin`, password `JENKINS_ADMIN_PASSWORD` from `platform/.env`.
Everything (users, tools `jdk25` + `maven3`, credentials `artifactory` + `floci-aws`) comes from
`jenkins/casc/jenkins.yaml`; change it there and `docker compose up -d --build jenkins`.

## Floci ECR — pushing an image
```bash
aws ecr create-repository --repository-name <repo>           # with AWS_ENDPOINT_URL=http://localhost:4566
aws ecr get-login-password | docker login -u AWS --password-stdin localhost:5100
docker tag <img> localhost:5100/000000000000/us-east-1/<repo>:<tag>
docker push      localhost:5100/000000000000/us-east-1/<repo>:<tag>
# Lambda ImageUri: 000000000000.dkr.ecr.us-east-1.localhost:4566/<repo>:<tag>
```

## Handy AWS CLI setup for Floci
```bash
export AWS_ACCESS_KEY_ID=test AWS_SECRET_ACCESS_KEY=test AWS_DEFAULT_REGION=us-east-1
export AWS_ENDPOINT_URL=http://localhost:4566
```
(PowerShell: `$env:AWS_ENDPOINT_URL="http://localhost:4566"` etc.)

## Reset everything
```bash
cd platform && docker compose down -v     # -v deletes Floci, Artifactory and Jenkins data
```
