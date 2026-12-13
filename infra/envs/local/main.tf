# Walking-skeleton infrastructure (Phase 2):
#   S3 inbound  --(ObjectCreated incoming/*.csv)-->  SQS file-events (+DLQ)  -->  Lambda csv-converter
#   Lambda      --> S3 outbound processed/*.psv
#
# Deliberately flat for now. Phase 5 splits this into modules, moves state to S3 (ADR 0007) and adds
# DynamoDB/SNS. The resource names and the shape stay the same.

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
      ecr    = endpoints.value
      iam    = endpoints.value
      lambda = endpoints.value
      logs   = endpoints.value
      s3     = endpoints.value
      sqs    = endpoints.value
      sts    = endpoints.value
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
        Sid      = "ReadIncoming"
        Effect   = "Allow"
        Action   = ["s3:GetObject"]
        Resource = "${aws_s3_bucket.inbound.arn}/incoming/*"
      },
      {
        Sid    = "WriteOutputs"
        Effect = "Allow"
        Action = ["s3:PutObject"]
        Resource = [
          "${aws_s3_bucket.outbound.arn}/processed/*", # FR2 ledger files
          "${aws_s3_bucket.outbound.arn}/rejected/*",  # FR4 rejected rows
        ]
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
        OUTBOUND_BUCKET = aws_s3_bucket.outbound.bucket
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
