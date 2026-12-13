variable "queue_name" {
  description = "Name of the work queue; the dead-letter queue is <queue_name>-dlq."
  type        = string
}

variable "source_bucket_id" {
  type = string
}

variable "source_bucket_arn" {
  type = string
}

variable "filter_prefix" {
  type    = string
  default = "incoming/"
}

variable "filter_suffix" {
  type    = string
  default = ".csv"
}

variable "visibility_timeout_seconds" {
  description = "At least 6x the consumer's timeout (AWS guidance for Lambda event sources)."
  type        = number
}

variable "max_receive_count" {
  description = "Attempts before a message moves to the DLQ (NFR3)."
  type        = number
  default     = 3
}
