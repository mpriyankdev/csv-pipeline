variable "table_name" {
  type    = string
  default = "file-jobs"
}

variable "topic_name" {
  type    = string
  default = "file-processing-results"
}

variable "audit_queue_name" {
  type    = string
  default = "results-audit"
}

variable "deletion_protection" {
  description = "Protect the job table from deletion. Off only for throwaway environments (local)."
  type        = bool
  default     = true
}

variable "point_in_time_recovery" {
  description = "Continuous backups of the job table (restore to any second of the last 35 days)."
  type        = bool
  default     = true
}
