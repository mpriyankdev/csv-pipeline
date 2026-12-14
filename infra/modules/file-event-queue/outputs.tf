output "queue_arn" {
  value = aws_sqs_queue.this.arn
}

output "queue_url" {
  value = aws_sqs_queue.this.url
}

output "dlq_arn" {
  value = aws_sqs_queue.dlq.arn
}

output "dlq_url" {
  value = aws_sqs_queue.dlq.url
}

output "visibility_timeout_seconds" {
  value = aws_sqs_queue.this.visibility_timeout_seconds
}

output "max_receive_count" {
  value = var.max_receive_count
}

output "dlq_name" {
  description = "For the DLQ alarm (AWS/SQS metrics are keyed by queue name)."
  value       = aws_sqs_queue.dlq.name
}
