# Real AWS environment (NFR7). NEVER APPLIED in this project: there is no AWS account. It is validated and
# tested (tofu validate / tofu test, CI from Phase 6) to prove that the modules need nothing Floci-specific:
# compared with envs/local, only the provider (no endpoints), the backend and the protections differ.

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

}

module "operations_alarms" {
  source = "../../modules/operations-alarms"

  function_name     = module.converter_lambda.function_name
  dlq_name          = module.file_event_queue.dlq_name
  metrics_namespace = module.converter_lambda.metrics_namespace

  # AWS sends each address a confirmation link; alerts start once it is clicked. No address in the repo:
  # set alert_emails in an *.auto.tfvars file (git-ignored, loaded automatically), e.g. alerts.auto.tfvars.
  alert_emails = var.alert_emails
}
