# How an upload becomes work: S3 ObjectCreated (prefix/suffix filtered) -> SQS queue -> (consumer), with a
# dead-letter queue after max_receive_count failed attempts. ADR 0001.

resource "aws_sqs_queue" "dlq" {
  name                      = "${var.queue_name}-dlq"
  message_retention_seconds = 1209600 # 14 days (the maximum): time to investigate and replay
}

resource "aws_sqs_queue" "this" {
  name = var.queue_name
  # Set by the caller from the consumer's timeout (AWS guidance: at least 6x), so a message is not
  # redelivered while still being processed.
  visibility_timeout_seconds = var.visibility_timeout_seconds
  message_retention_seconds  = 345600 # 4 days

  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.dlq.arn
    maxReceiveCount     = var.max_receive_count
  })
}

# Only the source bucket may publish to the queue.
resource "aws_sqs_queue_policy" "this" {
  queue_url = aws_sqs_queue.this.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "AllowInboundBucketNotifications"
      Effect    = "Allow"
      Principal = { Service = "s3.amazonaws.com" }
      Action    = "sqs:SendMessage"
      Resource  = aws_sqs_queue.this.arn
      Condition = { ArnEquals = { "aws:SourceArn" = var.source_bucket_arn } }
    }]
  })
}

# A bucket has exactly one notification configuration: this module owns it for the source bucket.
resource "aws_s3_bucket_notification" "this" {
  bucket = var.source_bucket_id

  queue {
    queue_arn     = aws_sqs_queue.this.arn
    events        = ["s3:ObjectCreated:*"]
    filter_prefix = var.filter_prefix
    filter_suffix = var.filter_suffix
  }

  depends_on = [aws_sqs_queue_policy.this] # S3 validates it may send before saving the config
}
