output "function_name" {
  value = aws_lambda_function.this.function_name
}

output "function_arn" {
  value = aws_lambda_function.this.arn
}

output "image_uri" {
  value = aws_lambda_function.this.image_uri
}

output "role_arn" {
  value = aws_iam_role.this.arn
}

output "job_lease_seconds" {
  value = local.job_lease_seconds
}

output "environment" {
  description = "The function's environment variables (no secrets here by design)."
  value       = aws_lambda_function.this.environment[0].variables
}

output "tags" {
  value = aws_lambda_function.this.tags
}

output "timeout_seconds" {
  value = aws_lambda_function.this.timeout
}

output "metrics_namespace" {
  description = "Where the function publishes its job metrics (alarms read from here)."
  value       = var.metrics_namespace
}
