# Local environment:
#   S3 inbound  --(ObjectCreated incoming/*.csv)-->  SQS file-events (+DLQ)  -->  Lambda csv-converter
#   Lambda      --> S3 outbound processed/*.psv, rejected/*.rejected.csv
#               --> S3 inbound archive/ or failed/ (+ .error.json), then deletes incoming/ (FR7, FR9)
#               --> DynamoDB file-jobs (job record + idempotency, FR5/FR8)
#               --> SNS file-processing-results --> SQS results-audit (FR6)
#
# Deliberately flat for now. Phase 5 splits this into modules and moves state to S3 (ADR 0007).
# The resource names and the shape stay the same.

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
  name            = "csv-converter"
  inbound_bucket  = "${var.env}-acme-txn-inbound"
  outbound_bucket = "${var.env}-acme-txn-outbound"
  # A claim must outlive the invocation holding it, or a slow but healthy attempt could be taken over (ADR 0010)
  job_lease_seconds = var.lambda_timeout_seconds + 30
}

data "aws_ecr_repository" "app" {
  name = local.name # created by infra/bootstrap
}

# ---------------------------------------------------------------- S3
resource "aws_s3_bucket" "inbound" {
  bucket        = local.inbound_bucket
  force_destroy = var.env == "local" # local only: allow tofu destroy with objects inside
}

resource "aws_s3_bucket" "outbound" {
  bucket        = local.outbound_bucket
  force_destroy = var.env == "local"
}

# Incomplete multipart uploads are invisible but billed. Ours are aborted explicitly; this catches the ones
# left by a crash mid-upload (ours in outbound, partners' in inbound). ADR 0011.
resource "aws_s3_bucket_lifecycle_configuration" "abort_incomplete_uploads" {
  for_each = {
    inbound  = aws_s3_bucket.inbound.id
    outbound = aws_s3_bucket.outbound.id
  }
  bucket = each.value

  rule {
    id     = "abort-incomplete-multipart-uploads"
    status = "Enabled"
    filter {}
    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }
}

# ---------------------------------------------------------------- SQS (+ DLQ)
resource "aws_sqs_queue" "file_events_dlq" {
  name                      = "file-events-dlq"
  message_retention_seconds = 1209600 # 14 days (the maximum): time to investigate and replay
}

resource "aws_sqs_queue" "file_events" {
  name = "file-events"
  # AWS guidance: at least 6x the function timeout, so a message is not redelivered while still being processed.
  visibility_timeout_seconds = 6 * var.lambda_timeout_seconds
  message_retention_seconds  = 345600 # 4 days

  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.file_events_dlq.arn
    maxReceiveCount     = 3 # NFR3: 3 attempts, then DLQ
  })
}

# Only the inbound bucket may publish to the queue.
resource "aws_sqs_queue_policy" "file_events" {
  queue_url = aws_sqs_queue.file_events.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "AllowInboundBucketNotifications"
      Effect    = "Allow"
      Principal = { Service = "s3.amazonaws.com" }
      Action    = "sqs:SendMessage"
      Resource  = aws_sqs_queue.file_events.arn
      Condition = { ArnEquals = { "aws:SourceArn" = aws_s3_bucket.inbound.arn } }
    }]
  })
}

resource "aws_s3_bucket_notification" "inbound" {
  bucket = aws_s3_bucket.inbound.id

  queue {
    queue_arn     = aws_sqs_queue.file_events.arn
    events        = ["s3:ObjectCreated:*"]
    filter_prefix = "incoming/"
    filter_suffix = ".csv"
  }

  depends_on = [aws_sqs_queue_policy.file_events] # S3 validates it may send before saving the config
}

# ---------------------------------------------------------------- Job records (FR5, FR8; ADR 0005, 0010)
resource "aws_dynamodb_table" "file_jobs" {
  name         = "file-jobs"
  billing_mode = "PAY_PER_REQUEST" # spiky, low volume: no capacity planning
  hash_key     = "jobId"           # <bucket>/<key>#<etag>

  attribute {
    name = "jobId"
    type = "S"
  }

  # Job records are the audit trail: protect them outside local (Phase 5 adds point-in-time recovery).
  deletion_protection_enabled = var.env != "local"
}

# ---------------------------------------------------------------- Result events (FR6; ADR 0005)
resource "aws_sns_topic" "results" {
  name = "file-processing-results"
}

# Stand-in for downstream consumers; also an audit log of every event (14 days).
resource "aws_sqs_queue" "results_audit" {
  name                      = "results-audit"
  message_retention_seconds = 1209600
}

resource "aws_sqs_queue_policy" "results_audit" {
  queue_url = aws_sqs_queue.results_audit.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "AllowResultsTopic"
      Effect    = "Allow"
      Principal = { Service = "sns.amazonaws.com" }
      Action    = "sqs:SendMessage"
      Resource  = aws_sqs_queue.results_audit.arn
      Condition = { ArnEquals = { "aws:SourceArn" = aws_sns_topic.results.arn } }
    }]
  })
}

resource "aws_sns_topic_subscription" "results_audit" {
  topic_arn = aws_sns_topic.results.arn
  protocol  = "sqs"
  endpoint  = aws_sqs_queue.results_audit.arn
  # No raw delivery: the SNS envelope (MessageId, Timestamp, TopicArn, attributes) is kept for audit.

  depends_on = [aws_sqs_queue_policy.results_audit]
}

# ---------------------------------------------------------------- IAM (already scoped; Phase 5 reviews it)
resource "aws_iam_role" "lambda" {
  name = "${local.name}-lambda"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "lambda.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })
}

resource "aws_iam_role_policy" "lambda" {
  name = "${local.name}-lambda"
  role = aws_iam_role.lambda.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "Logs"
        Effect   = "Allow"
        Action   = ["logs:CreateLogStream", "logs:PutLogEvents"]
        Resource = "${aws_cloudwatch_log_group.lambda.arn}:*"
      },
      {
        Sid      = "ConsumeFileEvents"
        Effect   = "Allow"
        Action   = ["sqs:ReceiveMessage", "sqs:DeleteMessage", "sqs:GetQueueAttributes", "sqs:ChangeMessageVisibility"]
        Resource = aws_sqs_queue.file_events.arn
      },
      {
        # Read (and copy from) the source; delete it once archived (FR9). Deletes are ETag-conditional.
        Sid      = "ConsumeIncoming"
        Effect   = "Allow"
        Action   = ["s3:GetObject", "s3:DeleteObject"]
        Resource = "${aws_s3_bucket.inbound.arn}/incoming/*"
      },
      {
        # s3:PutObject also covers CreateMultipartUpload, UploadPart and CompleteMultipartUpload.
        Sid    = "WriteOutputs"
        Effect = "Allow"
        Action = ["s3:PutObject", "s3:AbortMultipartUpload"]
        Resource = [
          "${aws_s3_bucket.outbound.arn}/processed/*", # FR2 ledger files
          "${aws_s3_bucket.outbound.arn}/rejected/*",  # FR4 rejected rows
          "${aws_s3_bucket.inbound.arn}/archive/*",    # FR9 processed sources
          "${aws_s3_bucket.inbound.arn}/failed/*",     # FR7 failed sources + .error.json
        ]
      },
      {
        # No Scan/Query/DeleteItem: the Lambda only ever touches one job by its key.
        Sid      = "JobRecords"
        Effect   = "Allow"
        Action   = ["dynamodb:GetItem", "dynamodb:PutItem", "dynamodb:UpdateItem"]
        Resource = aws_dynamodb_table.file_jobs.arn
      },
      {
        Sid      = "PublishResults"
        Effect   = "Allow"
        Action   = ["sns:Publish"]
        Resource = aws_sns_topic.results.arn
      }
    ]
  })
}

# ---------------------------------------------------------------- Lambda
# Created by us (not implicitly by Lambda) so retention is set and tofu destroy removes it.
resource "aws_cloudwatch_log_group" "lambda" {
  name              = "/aws/lambda/${local.name}"
  retention_in_days = 14
}

resource "aws_lambda_function" "app" {
  function_name = local.name
  role          = aws_iam_role.lambda.arn
  package_type  = "Image"
  # A new tag per build (never :latest): a changed image_uri is what makes tofu update the function.
  image_uri     = "${data.aws_ecr_repository.app.repository_url}:${var.image_tag}"
  architectures = ["x86_64"]
  memory_size   = var.lambda_memory_mb
  timeout       = var.lambda_timeout_seconds

  environment {
    variables = merge(
      {
        OUTBOUND_BUCKET   = aws_s3_bucket.outbound.bucket
        JOBS_TABLE        = aws_dynamodb_table.file_jobs.name
        RESULTS_TOPIC_ARN = aws_sns_topic.results.arn
        JOB_LEASE_SECONDS = tostring(local.job_lease_seconds)
      },
      # Floci only: point the SDK at the emulator from inside the Lambda container.
      var.lambda_aws_endpoint == null ? {} : {
        AWS_ENDPOINT_URL = var.lambda_aws_endpoint
        S3_PATH_STYLE    = "true"
      }
    )
  }

  depends_on = [aws_cloudwatch_log_group.lambda, aws_iam_role_policy.lambda]
}

resource "aws_lambda_event_source_mapping" "file_events" {
  event_source_arn        = aws_sqs_queue.file_events.arn
  function_name           = aws_lambda_function.app.arn
  batch_size              = 1                           # one file per invocation (ADR 0001)
  function_response_types = ["ReportBatchItemFailures"] # retry only failed messages
}
