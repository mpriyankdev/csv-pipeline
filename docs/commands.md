# Command reference

Plain commands to inspect and operate the local platform, without the project scripts. Every command here was
run against the platform on 2026-12-15. Bash (Git Bash on Windows) from the repository root. Explanations and
procedures are in the [runbook](runbook.md).

## 0. Session setup
```bash
# AWS CLI against Floci (never use these values against real AWS)
export AWS_ACCESS_KEY_ID=test AWS_SECRET_ACCESS_KEY=test AWS_DEFAULT_REGION=us-east-1
export AWS_ENDPOINT_URL=http://localhost:4566
Q=http://localhost:4566/000000000000        # queue URL prefix as seen from the laptop

# Passwords for Jenkins and Artifactory calls (from the git-ignored platform/.env)
set -a; . platform/.env; set +a
```
Windows notes:
- Git Bash rewrites paths that start with `/`. Put `MSYS_NO_PATHCONV=1` in front of commands with a log group
  (`/aws/lambda/...`) or a path inside a container.
- `aws.exe` prints CRLF: add `| tr -d '\r'` before using text output in scripts or comparisons.

## 1. Platform (Docker Compose)
```bash
docker compose -f platform/docker-compose.yml up -d            # start (add --build after Jenkins image changes)
docker compose -f platform/docker-compose.yml ps               # status of the four services
docker compose -f platform/docker-compose.yml logs -f --tail 50 floci     # or artifactory, jenkins
docker compose -f platform/docker-compose.yml restart jenkins
docker compose -f platform/docker-compose.yml stop             # stop, keep containers and data
docker compose -f platform/docker-compose.yml down             # remove containers, KEEP data (volumes)
# docker compose -f platform/docker-compose.yml down -v        # also DELETES all data: Floci, Artifactory, Jenkins

# Containers Floci starts itself (not part of compose): console, ECR registry, warm Lambdas
docker ps --format '{{.Names}}\t{{.Status}}\t{{.Ports}}' | grep floci-aws
docker rm -f $(docker ps -aq --filter name=floci-aws)          # stop them (Floci recreates them when needed)

docker stats --no-stream --format '{{.Name}}\t{{.CPUPerc}}\t{{.MemUsage}}'   # memory/CPU, e.g. of a running Lambda
docker volume ls --filter name=csv-pipeline_                   # where the data lives (4 volumes)
```

### Health
```bash
curl -s localhost:4566/_floci/health                           # {"status":"UP",...}
curl -s localhost:8082/artifactory/api/system/ping             # OK (about 90 s after a start)
curl -s -o /dev/null -w '%{http_code}\n' localhost:8080/login  # 200
```

| UI | URL |
|---|---|
| Floci console | http://localhost:4500 (Floci starts it as container `floci-aws-ui` on first use; also http://localhost:4566/_floci/ui) |
| Jenkins | http://localhost:8080 (`admin` / `JENKINS_ADMIN_PASSWORD`) |
| Artifactory | http://localhost:8082 |

## 2. S3
```bash
aws s3 ls                                                       # buckets
aws s3 ls s3://local-acme-txn-inbound/ --recursive --human-readable
aws s3 ls s3://local-acme-txn-outbound/processed/ --recursive

# Drop a file for processing (key: incoming/<partner>/<yyyy-mm-dd>/<name>.csv)
aws s3 cp my.csv s3://local-acme-txn-inbound/incoming/partner-a/2026-12-15/my.csv

# Read the outputs
aws s3 cp s3://local-acme-txn-outbound/processed/partner-a/2026-12-15/my.psv -
aws s3 cp s3://local-acme-txn-outbound/rejected/partner-a/2026-12-15/my.rejected.csv -
aws s3 ls s3://local-acme-txn-inbound/archive/ --recursive | grep partner-a
aws s3 ls s3://local-acme-txn-inbound/failed/ --recursive       # unprocessable files + .error.json

# ETag of an object (part of the job id)
aws s3api head-object --bucket local-acme-txn-inbound --key <key> --query ETag --output text

# Which events the bucket sends to SQS
aws s3api get-bucket-notification-configuration --bucket local-acme-txn-inbound
```

## 3. SQS
```bash
aws sqs list-queues
# Depth of every queue: visible and in flight
for q in file-events file-events-dlq results-audit ops-alerts; do
  echo "$q $(aws sqs get-queue-attributes --queue-url $Q/$q \
    --attribute-names ApproximateNumberOfMessages ApproximateNumberOfMessagesNotVisible \
    --query 'Attributes.[ApproximateNumberOfMessages,ApproximateNumberOfMessagesNotVisible]' --output text)"
done
aws sqs get-queue-attributes --queue-url $Q/file-events --attribute-names RedrivePolicy VisibilityTimeout

# Look into the DLQ without taking messages away (visibility 0); poison messages carry poisonReason
aws sqs receive-message --queue-url $Q/file-events-dlq --max-number-of-messages 10 --visibility-timeout 0 \
  --message-attribute-names All --query 'Messages[].[MessageAttributes.poisonReason.StringValue,Body]' --output text

# Result events (SNS envelope; the event JSON is in "Message")
aws sqs receive-message --queue-url $Q/results-audit --max-number-of-messages 10 --visibility-timeout 0 \
  --query 'Messages[].Body' --output text
# Alarm notifications
aws sqs receive-message --queue-url $Q/ops-alerts --max-number-of-messages 10 --visibility-timeout 0 \
  --query 'Messages[].Body' --output text

# Redrive the DLQ (only messages WITHOUT poisonReason; always give the destination)
aws sqs start-message-move-task --source-arn arn:aws:sqs:us-east-1:000000000000:file-events-dlq \
  --destination-arn arn:aws:sqs:us-east-1:000000000000:file-events
aws sqs list-message-move-tasks --source-arn arn:aws:sqs:us-east-1:000000000000:file-events-dlq

aws sqs purge-queue --queue-url $Q/ops-alerts                  # empty a queue (results-audit, ops-alerts)
```

## 4. DynamoDB (job records)
```bash
aws dynamodb list-tables
aws dynamodb describe-table --table-name file-jobs --query 'Table.[ItemCount,DeletionProtectionEnabled]'

# All jobs: key, status, attempt
aws dynamodb scan --table-name file-jobs --projection-expression 'objectKey,#s,attempt' \
  --expression-attribute-names '{"#s":"status"}' \
  --query 'Items[].[objectKey.S,status.S,attempt.N]' --output text | sort

# One job: jobId = <bucket>/<key>#<etag without quotes>
aws dynamodb get-item --table-name file-jobs --consistent-read \
  --key '{"jobId":{"S":"local-acme-txn-inbound/incoming/partner-a/2026-12-15/my.csv#<etag>"}}'

# Count FAILED jobs
aws dynamodb scan --table-name file-jobs --filter-expression '#s = :f' \
  --expression-attribute-names '{"#s":"status"}' --expression-attribute-values '{":f":{"S":"FAILED"}}' \
  --select COUNT --query Count

# Process identical bytes again (runbook procedure): delete the job record, then copy the file back
aws dynamodb delete-item --table-name file-jobs --key '{"jobId":{"S":"<jobId>"}}'
```

## 5. SNS
```bash
aws sns list-topics
aws sns list-subscriptions --query 'Subscriptions[].[TopicArn,Protocol,Endpoint]' --output text
```

## 6. Lambda
```bash
aws lambda get-function-configuration --function-name csv-converter \
  --query '[State,LastUpdateStatus,MemorySize,Timeout,PackageType]' --output text
aws lambda get-function --function-name csv-converter --query Code.ImageUri --output text      # image running
aws lambda list-tags --resource arn:aws:lambda:us-east-1:000000000000:function:csv-converter   # app.version, app.git-sha
aws lambda get-function-configuration --function-name csv-converter --query Environment.Variables
aws lambda list-event-source-mappings --function-name csv-converter \
  --query 'EventSourceMappings[].[EventSourceArn,State,BatchSize,ScalingConfig.MaximumConcurrency]' --output text

# Invoke directly with an S3 test event (does nothing, proves the function starts and answers)
aws lambda invoke --function-name csv-converter --cli-binary-format raw-in-base64-out \
  --payload '{"Records":[{"messageId":"manual-1","body":"{\"Event\":\"s3:TestEvent\"}"}]}' out.json && cat out.json
```

## 7. Logs (CloudWatch Logs)
```bash
MSYS_NO_PATHCONV=1 aws logs tail /aws/lambda/csv-converter --since 1h --format short
MSYS_NO_PATHCONV=1 aws logs tail /aws/lambda/csv-converter --follow --format short      # live

# Everything about one file (JSON lines carry objectKey, jobId, attempt, messageId, service.version)
MSYS_NO_PATHCONV=1 aws logs tail /aws/lambda/csv-converter --since 1h --format short | cut -d' ' -f2- \
  | grep '"objectKey":"incoming/partner-a/2026-12-15/my.csv"' | jq -r '.message'

# Errors in the last 2 hours
MSYS_NO_PATHCONV=1 aws logs filter-log-events --log-group-name /aws/lambda/csv-converter \
  --start-time $(( ($(date +%s) - 7200) * 1000 )) --filter-pattern '"ERROR"' --query 'events[].message'

# JVM settings and start-up time of the containers that started
MSYS_NO_PATHCONV=1 aws logs tail /aws/lambda/csv-converter --since 1h | grep -o 'JVM settings: [^"]*'
MSYS_NO_PATHCONV=1 aws logs tail /aws/lambda/csv-converter --since 1h | grep -o 'Started CsvConverterApplication[^"]*'

# Newest log streams (one per Lambda container)
MSYS_NO_PATHCONV=1 aws logs describe-log-streams --log-group-name /aws/lambda/csv-converter \
  --order-by LastEventTime --descending --max-items 3 --query 'logStreams[].logStreamName'
```

## 8. Metrics and alarms (CloudWatch)
```bash
aws cloudwatch list-metrics --namespace AcmeBank/CsvConverter --query 'Metrics[].MetricName' --output text
# One metric, summed over the last day (FilesProcessed, FilesFailed, RowsProcessed, RowsRejected, DurationMs)
aws cloudwatch get-metric-statistics --namespace AcmeBank/CsvConverter --metric-name FilesProcessed \
  --dimensions Name=FunctionName,Value=csv-converter --statistics Sum --period 86400 \
  --start-time "$(date -u -d '-1 day' +%FT%TZ)" --end-time "$(date -u +%FT%TZ)"

aws cloudwatch describe-alarms --alarm-name-prefix csv-converter \
  --query 'MetricAlarms[].[AlarmName,StateValue]' --output text
aws cloudwatch describe-alarm-history --alarm-name csv-converter-files-failed --history-item-type StateUpdate \
  --max-items 5 --query 'AlarmHistoryItems[].[Timestamp,HistorySummary]' --output text
```

## 9. ECR (images)
```bash
aws ecr describe-repositories --query 'repositories[].repositoryUri' --output text
aws ecr list-images --repository-name csv-converter --query 'imageIds[].imageTag' --output text
docker images | grep csv-converter                              # local copies
```

## 10. OpenTofu (needs the session setup above, also for init)
```bash
tofu -chdir=infra/envs/local init
tofu -chdir=infra/envs/local output                             # names, URLs, ARNs of the environment

# Drift check: plan with the values of the release that is running -> "No changes" expected
FN=arn:aws:lambda:us-east-1:000000000000:function:csv-converter
TAG=$(aws lambda get-function --function-name csv-converter --query Code.ImageUri --output text | tr -d '\r' | sed 's/.*://')
VER=$(aws lambda list-tags --resource $FN --query 'Tags."app.version"' --output text | tr -d '\r')
SHA=$(aws lambda list-tags --resource $FN --query 'Tags."app.git-sha"' --output text | tr -d '\r')
tofu -chdir=infra/envs/local plan -var image_tag=$TAG -var app_version=$VER -var app_git_sha=$SHA

tofu -chdir=infra/envs/local state list
tofu -chdir=infra/modules/converter-lambda test                 # module tests (mocked provider)
tofu fmt -check -recursive infra
```
Applying is done by CD or `deploy-local.sh`, because the image tag must be passed in.

## 11. Jenkins (REST API)
```bash
curl -s -u admin:$JENKINS_ADMIN_PASSWORD \
  'http://localhost:8080/job/csv-pipeline/job/main/lastBuild/api/json?tree=number,result,description'
curl -s -u admin:$JENKINS_ADMIN_PASSWORD \
  'http://localhost:8080/job/csv-pipeline-cd/lastBuild/api/json?tree=number,result,description'
curl -s -u admin:$JENKINS_ADMIN_PASSWORD 'http://localhost:8080/job/csv-pipeline-cd/lastBuild/consoleText' | tail -40
```

## 12. Artifactory (REST API)
```bash
A=http://localhost:8082/artifactory
curl -s -u $ARTIFACTORY_USER:$ARTIFACTORY_PASSWORD $A/api/storage/libs-release-local/com/acmebank/csv-converter/  # versions
curl -s -u $ARTIFACTORY_USER:$ARTIFACTORY_PASSWORD \
  "$A/api/storage/libs-release-local/com/acmebank/csv-converter/<version>/csv-converter-<version>-lambda.zip?properties"  # git.sha, build.url
curl -s -u $ARTIFACTORY_USER:$ARTIFACTORY_PASSWORD -O \
  $A/libs-release-local/com/acmebank/csv-converter/<version>/csv-converter-<version>-lambda.zip                  # download
```

## 13. Security scan (Trivy runs inside the Jenkins container)
```bash
IMAGE=$(aws lambda get-function --function-name csv-converter --query Code.ImageUri --output text | tr -d '\r')
MSYS_NO_PATHCONV=1 docker exec jenkins trivy image --quiet --scanners vuln --ignore-unfixed \
  --severity CRITICAL,HIGH $IMAGE                               # the image the function runs
MSYS_NO_PATHCONV=1 docker exec jenkins trivy image --quiet --scanners vuln --ignore-unfixed \
  --severity CRITICAL,HIGH public.ecr.aws/lambda/java:25        # the newest base image (runbook: base image check)
```

## 14. Build and test (Maven, in `app/`)
```bash
cd app
./mvnw verify                        # unit + integration tests (Docker needed) + coverage gate
./mvnw verify -DskipITs              # without Docker
./mvnw test -Dtest=RowValidatorTest  # one test class
```
