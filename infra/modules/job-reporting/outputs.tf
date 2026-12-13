output "table_name" {
  value = aws_dynamodb_table.jobs.name
}

output "table_arn" {
  value = aws_dynamodb_table.jobs.arn
}

output "topic_arn" {
  value = aws_sns_topic.results.arn
}

output "audit_queue_url" {
  value = aws_sqs_queue.audit.url
}
