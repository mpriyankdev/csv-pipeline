variable "inbound_bucket_name" {
  description = "Bucket partners upload to (incoming/), also holding archive/ and failed/."
  type        = string
}

variable "outbound_bucket_name" {
  description = "Bucket for the converted ledger files (processed/) and rejected rows (rejected/)."
  type        = string
}

variable "force_destroy" {
  description = "Allow destroying non-empty buckets. Only for throwaway environments (local)."
  type        = bool
  default     = false
}
