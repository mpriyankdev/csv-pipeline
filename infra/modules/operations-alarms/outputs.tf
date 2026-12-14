output "topic_arn" {
  value = aws_sns_topic.ops.arn
}

output "alert_queue_url" {
  description = "null without an SQS subscriber."
  value       = try(aws_sqs_queue.alerts[0].url, null)
}

output "alarm_names" {
  value = [
    aws_cloudwatch_metric_alarm.dlq_not_empty.alarm_name,
    aws_cloudwatch_metric_alarm.function_errors.alarm_name,
    aws_cloudwatch_metric_alarm.files_failed.alarm_name,
  ]
}
