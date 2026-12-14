# Operations alarms (NFR4, ADR 0015): tell a person when the pipeline needs one. Every alarm notifies the
# ops topic when it fires (ALARM) and when it clears (OK), so an alert is never left without its "resolved".
# Missing data counts as fine: no files, no DLQ messages and no errors are all "nothing to do".

# Not encrypted at rest: SNS encryption requires KMS, deferred until there is a real account (ADR 0012), with
# the same expiry as the results topic. Alarm notifications carry alarm names and counts, no file or row data.
#trivy:ignore:AWS-0095:exp:2027-06-30
resource "aws_sns_topic" "ops" {
  name = var.topic_name
}

locals {
  actions = [aws_sns_topic.ops.arn]
}

# Messages that used up their retries (3 receives): a file was not processed and will not be by itself.
resource "aws_cloudwatch_metric_alarm" "dlq_not_empty" {
  alarm_name          = "${var.function_name}-dlq-not-empty"
  alarm_description   = "Messages in ${var.dlq_name}: files that failed 3 times. Runbook: Phase 4, DLQ redrive."
  namespace           = "AWS/SQS"
  metric_name         = "ApproximateNumberOfMessagesVisible"
  dimensions          = { QueueName = var.dlq_name }
  statistic           = "Maximum"
  period              = var.period_seconds
  evaluation_periods  = 1
  comparison_operator = "GreaterThanThreshold"
  threshold           = 0
  treat_missing_data  = "notBreaching"
  alarm_actions       = local.actions
  ok_actions          = local.actions
}

# The function itself failed: crash, timeout, out of memory, broken start-up. A bad file is NOT an error
# here: the handler reports it per message (batch item failure), so it shows up as retries and the DLQ.
resource "aws_cloudwatch_metric_alarm" "function_errors" {
  alarm_name          = "${var.function_name}-errors"
  alarm_description   = "Invocations of ${var.function_name} failed (crash, timeout, OOM). Runbook: Phase 8, alarms."
  namespace           = "AWS/Lambda"
  metric_name         = "Errors"
  dimensions          = { FunctionName = var.function_name }
  statistic           = "Sum"
  period              = var.period_seconds
  evaluation_periods  = 1
  comparison_operator = "GreaterThanThreshold"
  threshold           = 0
  treat_missing_data  = "notBreaching"
  alarm_actions       = local.actions
  ok_actions          = local.actions
}

# A partner sent a file that could not be used at all (FAILED: bad header, no valid rows). The pipeline is
# fine; the partner must be contacted. Uses the job metrics (FilesFailed is sent as 0 for every good file).
resource "aws_cloudwatch_metric_alarm" "files_failed" {
  alarm_name          = "${var.function_name}-files-failed"
  alarm_description   = "Files ended FAILED: see the job records / failed/ prefix and contact the partner. Runbook: Phase 8, alarms."
  namespace           = var.metrics_namespace
  metric_name         = "FilesFailed"
  dimensions          = { FunctionName = var.function_name }
  statistic           = "Sum"
  period              = var.period_seconds
  evaluation_periods  = 1
  comparison_operator = "GreaterThanThreshold"
  threshold           = 0
  treat_missing_data  = "notBreaching"
  alarm_actions       = local.actions
  ok_actions          = local.actions
}

# Optional SQS subscriber, same pattern as the results audit queue (job-reporting).
resource "aws_sqs_queue" "alerts" {
  count                     = var.alert_queue_name == null ? 0 : 1
  name                      = var.alert_queue_name
  message_retention_seconds = 1209600
  sqs_managed_sse_enabled   = true
}

resource "aws_sqs_queue_policy" "alerts" {
  count     = var.alert_queue_name == null ? 0 : 1
  queue_url = aws_sqs_queue.alerts[0].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "AllowOpsTopic"
      Effect    = "Allow"
      Principal = { Service = "sns.amazonaws.com" }
      Action    = "sqs:SendMessage"
      Resource  = aws_sqs_queue.alerts[0].arn
      Condition = { ArnEquals = { "aws:SourceArn" = aws_sns_topic.ops.arn } }
    }]
  })
}

resource "aws_sns_topic_subscription" "alerts_queue" {
  count     = var.alert_queue_name == null ? 0 : 1
  topic_arn = aws_sns_topic.ops.arn
  protocol  = "sqs"
  endpoint  = aws_sqs_queue.alerts[0].arn

  depends_on = [aws_sqs_queue_policy.alerts]
}

resource "aws_sns_topic_subscription" "alerts_email" {
  for_each  = toset(var.alert_emails)
  topic_arn = aws_sns_topic.ops.arn
  protocol  = "email"
  endpoint  = each.value
}
