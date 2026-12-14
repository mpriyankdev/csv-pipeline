# The csv-converter Lambda (container image, ADR 0002/0008), its least-privilege role (NFR8), its log group
# and the SQS event source mapping. Every permission is scoped to an ARN passed in by the caller.

locals {
  # A claim must outlive the invocation holding it, or a slow but healthy attempt could be taken over (ADR 0010)
  job_lease_seconds = var.timeout_seconds + 30
}

# Created by us (not implicitly by Lambda) so retention is set and tofu destroy removes it.
resource "aws_cloudwatch_log_group" "this" {
  name              = "/aws/lambda/${var.function_name}"
  retention_in_days = var.log_retention_days
}

resource "aws_iam_role" "this" {
  name = "${var.function_name}-lambda"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "lambda.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })
}

resource "aws_iam_role_policy" "this" {
  name = "${var.function_name}-lambda"
  role = aws_iam_role.this.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "Logs"
        Effect   = "Allow"
        Action   = ["logs:CreateLogStream", "logs:PutLogEvents"]
        Resource = "${aws_cloudwatch_log_group.this.arn}:*"
      },
      {
        Sid      = "ConsumeFileEvents"
        Effect   = "Allow"
        Action   = ["sqs:ReceiveMessage", "sqs:DeleteMessage", "sqs:GetQueueAttributes", "sqs:ChangeMessageVisibility"]
        Resource = var.event_queue_arn
      },
      {
        # Read (and copy from) the source; delete it once archived (FR9). Deletes are ETag-conditional.
        Sid      = "ConsumeIncoming"
        Effect   = "Allow"
        Action   = ["s3:GetObject", "s3:DeleteObject"]
        Resource = "${var.inbound_bucket_arn}/incoming/*"
      },
      {
        # s3:PutObject also covers CreateMultipartUpload, UploadPart and CompleteMultipartUpload.
        Sid    = "WriteOutputs"
        Effect = "Allow"
        Action = ["s3:PutObject", "s3:AbortMultipartUpload"]
        Resource = [
          "${var.outbound_bucket_arn}/processed/*", # FR2 ledger files
          "${var.outbound_bucket_arn}/rejected/*",  # FR4 rejected rows
          "${var.inbound_bucket_arn}/archive/*",    # FR9 processed sources
          "${var.inbound_bucket_arn}/failed/*",     # FR7 failed sources + .error.json
        ]
      },
      {
        # No Scan/Query/DeleteItem: the Lambda only ever touches one job by its key.
        Sid      = "JobRecords"
        Effect   = "Allow"
        Action   = ["dynamodb:GetItem", "dynamodb:PutItem", "dynamodb:UpdateItem"]
        Resource = var.jobs_table_arn
      },
      {
        Sid      = "PublishResults"
        Effect   = "Allow"
        Action   = ["sns:Publish"]
        Resource = var.results_topic_arn
      },
      {
        # Poison messages (unreadable bodies) go straight to the DLQ instead of 3 useless deliveries (ADR 0016).
        # Only this queue: the function can never write into file-events (or anything else) itself.
        Sid      = "DeadLetterPoisonMessages"
        Effect   = "Allow"
        Action   = ["sqs:SendMessage"]
        Resource = var.dead_letter_queue_arn
      },
      {
        # PutMetricData has no resource-level permissions: AWS only accepts "*". The namespace condition is how
        # it is narrowed: the function can write metrics only into its own namespace (ADR 0015).
        Sid      = "PublishMetrics"
        Effect   = "Allow"
        Action   = ["cloudwatch:PutMetricData"]
        Resource = "*"
        Condition = {
          StringEquals = { "cloudwatch:namespace" = var.metrics_namespace }
        }
      }
    ]
  })
}

resource "aws_lambda_function" "this" {
  function_name = var.function_name
  role          = aws_iam_role.this.arn
  package_type  = "Image"
  # A new tag per build (never :latest): a changed image_uri is what makes tofu update the function.
  image_uri     = var.image_uri
  architectures = ["x86_64"]
  memory_size   = var.memory_mb
  timeout       = var.timeout_seconds

  environment {
    variables = merge(
      {
        OUTBOUND_BUCKET   = var.outbound_bucket_name
        JOBS_TABLE        = var.jobs_table_name
        RESULTS_TOPIC_ARN = var.results_topic_arn
        JOB_LEASE_SECONDS = tostring(local.job_lease_seconds)
        # The same value as the IAM condition on cloudwatch:namespace: code and permission cannot drift apart.
        METRICS_NAMESPACE = var.metrics_namespace
        # Where poison messages go (ADR 0016); the IAM statement above allows exactly this queue.
        DEAD_LETTER_QUEUE_URL = var.dead_letter_queue_url
        # JSON (ECS) logs with jobId/objectKey/attempt/messageId fields (NFR4, ADR 0015); read by Spring Boot
        # as logging.structured.format.console. Tests and laptop runs stay plain text.
        LOGGING_STRUCTURED_FORMAT_CONSOLE = "ecs"
      },
      var.extra_environment
    )
  }

  # Which release runs here (NFR6): read by people ("what's deployed?") and by CD (what to roll back to).
  tags = var.tags

  depends_on = [aws_cloudwatch_log_group.this, aws_iam_role_policy.this]
}

resource "aws_lambda_event_source_mapping" "this" {
  event_source_arn        = var.event_queue_arn
  function_name           = aws_lambda_function.this.arn
  batch_size              = 1                           # one file per invocation (ADR 0001)
  function_response_types = ["ReportBatchItemFailures"] # retry only failed messages

  # Caps parallel invocations at the poller instead of reserved concurrency: excess messages simply wait in
  # the queue. Reserved concurrency would THROTTLE, and for SQS a throttled invocation still counts as a
  # receive, so a burst of uploads could push healthy files into the DLQ (ADR 0012).
  scaling_config {
    maximum_concurrency = var.max_concurrency
  }
}
