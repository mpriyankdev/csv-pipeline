# Local environment:
#   S3 inbound  --(ObjectCreated incoming/*.csv)-->  SQS file-events (+DLQ)  -->  Lambda csv-converter
#   Lambda      --> S3 outbound processed/*.psv, rejected/*.rejected.csv
#               --> S3 inbound archive/ or failed/ (+ .error.json), then deletes incoming/ (FR7, FR9)
#               --> DynamoDB file-jobs (job record + idempotency, FR5/FR8)
#               --> SNS file-processing-results --> SQS results-audit (FR6)
#
# This root is wiring only: the resources live in infra/modules (ADR 0012); everything Floci-specific
# (endpoints, path-style S3, the in-container endpoint) is in this file. State: backend.tf (ADR 0007).

terraform {
  required_version = ">= 1.10"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.75"
    }
  }
}

provider "aws" {
  region = var.region

  # Floci (local AWS emulator) when aws_endpoint is set; real AWS when it is null.
  skip_credentials_validation = var.aws_endpoint != null
  skip_requesting_account_id  = var.aws_endpoint != null
  skip_metadata_api_check     = var.aws_endpoint != null
  s3_use_path_style           = var.aws_endpoint != null # <bucket>.localhost does not resolve

  dynamic "endpoints" {
    for_each = var.aws_endpoint == null ? [] : [var.aws_endpoint]
    content {
      dynamodb = endpoints.value
      ecr      = endpoints.value
      iam      = endpoints.value
      lambda   = endpoints.value
      logs     = endpoints.value
      s3       = endpoints.value
      sns      = endpoints.value
      sqs      = endpoints.value
      sts      = endpoints.value
    }
  }

  default_tags {
    tags = {
      project    = "csv-pipeline"
      env        = var.env
      managed-by = "opentofu"
    }
  }
}

locals {
  name = "csv-converter"
}

data "aws_ecr_repository" "app" {
  name = local.name # created by infra/bootstrap
}

module "data_buckets" {
  source = "../../modules/data-buckets"

  inbound_bucket_name  = "${var.env}-acme-txn-inbound"
  outbound_bucket_name = "${var.env}-acme-txn-outbound"
  force_destroy        = var.env == "local" # local only: allow tofu destroy with objects inside
}

module "file_event_queue" {
  source = "../../modules/file-event-queue"

  queue_name        = "file-events"
  source_bucket_id  = module.data_buckets.inbound_bucket_id
  source_bucket_arn = module.data_buckets.inbound_bucket_arn
  # AWS guidance: at least 6x the function timeout, so a message is not redelivered while still being processed.
  visibility_timeout_seconds = 6 * var.lambda_timeout_seconds
}

module "job_reporting" {
  source = "../../modules/job-reporting"

  deletion_protection = var.env != "local"
}

module "converter_lambda" {
  source = "../../modules/converter-lambda"

  function_name   = local.name
  image_uri       = "${data.aws_ecr_repository.app.repository_url}:${var.image_tag}"
  memory_mb       = var.lambda_memory_mb
  timeout_seconds = var.lambda_timeout_seconds

  event_queue_arn      = module.file_event_queue.queue_arn
  inbound_bucket_arn   = module.data_buckets.inbound_bucket_arn
  outbound_bucket_arn  = module.data_buckets.outbound_bucket_arn
  outbound_bucket_name = module.data_buckets.outbound_bucket
  jobs_table_name      = module.job_reporting.table_name
  jobs_table_arn       = module.job_reporting.table_arn
  results_topic_arn    = module.job_reporting.topic_arn

  dead_letter_queue_url = module.file_event_queue.dlq_url
  dead_letter_queue_arn = module.file_event_queue.dlq_arn

  tags = {
    "app.version" = var.app_version
    "app.git-sha" = var.app_git_sha
  }

  # Floci only. AWS_LAMBDA_INITIALIZATION_TYPE: real Lambda sets it ("on-demand"), Floci does not, and the
  # runtime's bootstrap adds two JVM defaults only then (its AOT cache, C1-only JIT). Without it, local runs measure
  # a JVM that AWS never runs (Phase 9, ADR 0016). The endpoint and path style point the SDK at the emulator.
  extra_environment = merge(
    { AWS_LAMBDA_INITIALIZATION_TYPE = "on-demand" },
    var.lambda_aws_endpoint == null ? {} : {
      AWS_ENDPOINT_URL = var.lambda_aws_endpoint
      S3_PATH_STYLE    = "true"
    }
  )
}

module "operations_alarms" {
  source = "../../modules/operations-alarms"

  function_name     = module.converter_lambda.function_name
  dlq_name          = module.file_event_queue.dlq_name
  metrics_namespace = module.converter_lambda.metrics_namespace

  # Floci evaluates alarms within about a minute; the smoke test reads the alerts from this queue.
  period_seconds   = 60
  alert_queue_name = "ops-alerts"
}
