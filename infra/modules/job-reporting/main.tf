# What happened to each file: the job table (FR5, idempotency FR8) and the result events (FR6), with an
# audit queue subscribed as a stand-in for downstream consumers. ADR 0005, 0010.

resource "aws_dynamodb_table" "jobs" {
  name         = var.table_name
  billing_mode = "PAY_PER_REQUEST" # spiky, low volume: no capacity planning
  hash_key     = "jobId"           # <bucket>/<key>#<etag>

  attribute {
    name = "jobId"
    type = "S"
  }

  # Job records are the audit trail: protected from deletion, and restorable to any second of the last
  # 35 days (point-in-time recovery). Encryption at rest is always on (AWS-owned key).
  deletion_protection_enabled = var.deletion_protection

  point_in_time_recovery {
    enabled = var.point_in_time_recovery
  }
}

# Not encrypted at rest: SNS encryption requires KMS, deferred until there is a real account (ADR 0012).
# The events carry file names and counts, no transaction data.
#trivy:ignore:AWS-0095:exp:2027-06-30
resource "aws_sns_topic" "results" {
  name = var.topic_name
}

# Stand-in for downstream consumers; also an audit log of every event (14 days).
resource "aws_sqs_queue" "audit" {
  name                      = var.audit_queue_name
  message_retention_seconds = 1209600
  sqs_managed_sse_enabled   = true
}

resource "aws_sqs_queue_policy" "audit" {
  queue_url = aws_sqs_queue.audit.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "AllowResultsTopic"
      Effect    = "Allow"
      Principal = { Service = "sns.amazonaws.com" }
      Action    = "sqs:SendMessage"
      Resource  = aws_sqs_queue.audit.arn
      Condition = { ArnEquals = { "aws:SourceArn" = aws_sns_topic.results.arn } }
    }]
  })
}

resource "aws_sns_topic_subscription" "audit" {
  topic_arn = aws_sns_topic.results.arn
  protocol  = "sqs"
  endpoint  = aws_sqs_queue.audit.arn
  # No raw delivery: the SNS envelope (MessageId, Timestamp, TopicArn, attributes) is kept for audit.

  depends_on = [aws_sqs_queue_policy.audit]
}
