output "inbound_bucket" {
  value = aws_s3_bucket.inbound.bucket
}

output "outbound_bucket" {
  value = aws_s3_bucket.outbound.bucket
}

output "file_events_queue_url" {
  value = aws_sqs_queue.file_events.url
}

output "file_events_dlq_url" {
  value = aws_sqs_queue.file_events_dlq.url
}

output "function_name" {
  value = aws_lambda_function.app.function_name
}

output "image_uri" {
  value = aws_lambda_function.app.image_uri
}
