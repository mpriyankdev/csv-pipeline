variable "topic_name" {
  description = "SNS topic every alarm notifies, on ALARM and again on OK (resolved)."
  type        = string
  default     = "ops-alerts"
}

variable "function_name" {
  description = "The converter function: its AWS/Lambda Errors and its FunctionName metrics dimension."
  type        = string
}

variable "dlq_name" {
  description = "Dead-letter queue of the file events: any message there needs a person (redrive procedure)."
  type        = string
}

variable "metrics_namespace" {
  description = "Namespace of the job metrics (the converter-lambda module's metrics_namespace)."
  type        = string
}

variable "period_seconds" {
  description = "Evaluation period of every alarm. AWS/SQS metrics arrive every 5 minutes on AWS; 60 suits Floci."
  type        = number
  default     = 300

  validation {
    condition     = contains([60, 300, 900, 3600], var.period_seconds)
    error_message = "period_seconds must be 60, 300, 900 or 3600."
  }
}

variable "alert_queue_name" {
  description = "Optional SQS subscriber (e.g. a paging tool's intake; Floci: the smoke test reads it). null = none."
  type        = string
  default     = null
}

variable "alert_emails" {
  description = "Optional email subscribers. AWS sends each a confirmation link first: alerts start after it is clicked."
  type        = list(string)
  default     = []
}
