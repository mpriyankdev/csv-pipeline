variable "function_name" {
  type    = string
  default = "csv-converter"
}

variable "image_uri" {
  description = "Full image URI with an immutable, unique tag (ADR 0008)."
  type        = string
}

variable "memory_mb" {
  type    = number
  default = 1024
}

variable "timeout_seconds" {
  description = "Function timeout. The job lease is derived from it (timeout + 30 s, ADR 0010)."
  type        = number
  default     = 60
}

variable "log_retention_days" {
  type    = number
  default = 14
}

variable "event_queue_arn" {
  description = "SQS queue the function consumes (file events)."
  type        = string
}

variable "inbound_bucket_arn" {
  type = string
}

variable "outbound_bucket_arn" {
  type = string
}

variable "outbound_bucket_name" {
  type = string
}

variable "jobs_table_name" {
  type = string
}

variable "jobs_table_arn" {
  type = string
}

variable "results_topic_arn" {
  type = string
}

variable "extra_environment" {
  description = "Additional environment variables, e.g. the Floci endpoint. Empty on real AWS."
  type        = map(string)
  default     = {}
}

variable "tags" {
  description = "Tags for the function, e.g. the release it runs (app.version, app.git-sha)."
  type        = map(string)
  default     = {}
}

variable "max_concurrency" {
  description = "Maximum concurrent invocations from the file-events queue (2-1000). Bounds load on DynamoDB/S3."
  type        = number
  default     = 10

  validation {
    condition     = var.max_concurrency >= 2 && var.max_concurrency <= 1000
    error_message = "SQS event source mappings accept a maximum_concurrency of 2 to 1000."
  }
}

variable "metrics_namespace" {
  description = "CloudWatch namespace of the job metrics (NFR4). The function may publish metrics only here."
  type        = string
  default     = "AcmeBank/CsvConverter"

  validation {
    condition     = !startswith(var.metrics_namespace, "AWS/") && length(var.metrics_namespace) > 0
    error_message = "The metrics namespace must not be empty or start with AWS/ (reserved for AWS services)."
  }
}

variable "dead_letter_queue_url" {
  description = "The file-events DLQ: poison messages are sent here directly (ADR 0016)."
  type        = string
}

variable "dead_letter_queue_arn" {
  description = "The same DLQ, for the IAM statement that allows exactly this queue."
  type        = string
}
