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

## Troubleshooting
**Artifactory never comes up; its log shows `password authentication failed for user "artifactory"`.**
`ARTIFACTORY_DB_PASSWORD` in `.env` was changed after the `artifactory-db-data` volume was created.
Postgres applies `POSTGRES_PASSWORD` only when it first creates its data directory, so the old
password is still in the database. Sync it without losing data, then restart Artifactory:
```bash
docker exec artifactory-db sh -c 'echo "ALTER USER artifactory PASSWORD :'"'"'pw'"'"';" | psql -q -U artifactory -d artifactory -v pw="$POSTGRES_PASSWORD"'
docker restart artifactory
```

**Artifactory UI stays blank, although `api/system/ping` returns `OK`.**
`frontend-service.log` repeats `First-time entitlement fetch failed: 12 UNIMPLEMENTED ... 404`.
The OSS image has no JFConnect service, but `system.yaml` enables it by default, so the UI backend
waits for entitlements forever. `docker-compose.yml` sets `JF_JFCONNECT_ENABLED=false` to prevent
this; if it reappears, check that variable is still present and recreate the container
(`docker compose up -d artifactory`).

## Reset everything
```bash
cd platform && docker compose down -v     # -v deletes Floci, Artifactory and Jenkins data
```
