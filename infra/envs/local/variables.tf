variable "env" {
  description = "Environment name; prefixes bucket names (<env>-acme-txn-inbound)."
  type        = string
  default     = "local"
}

variable "region" {
  type    = string
  default = "us-east-1"
}

variable "aws_endpoint" {
  description = "AWS API endpoint for OpenTofu itself (Floci from the host: http://localhost:4566). null = real AWS."
  type        = string
  default     = "http://localhost:4566"
}

variable "lambda_aws_endpoint" {
  description = "AWS API endpoint as seen from inside the Lambda container (Floci: http://floci:4566). null = real AWS."
  type        = string
  default     = "http://floci:4566"
}

variable "image_tag" {
  description = "Image tag in the csv-converter ECR repository: <git-sha>-<utc-timestamp>, set by the deploy script."
  type        = string

  validation {
    condition     = var.image_tag != "latest"
    error_message = "Use an immutable, unique tag (<git-sha>-<timestamp>), never 'latest'."
  }
}

variable "app_version" {
  description = "Release version deployed (CD: from Artifactory). Becomes the Lambda tag app.version."
  type        = string
  default     = "unknown"
}

variable "app_git_sha" {
  description = "Commit the release was built from. Becomes the Lambda tag app.git-sha."
  type        = string
  default     = "unknown"
}

variable "lambda_memory_mb" {
  type    = number
  default = 1024
}

variable "lambda_timeout_seconds" {
  description = "Function timeout. The queue visibility timeout is derived from it (6x)."
  type        = number
  default     = 60
}
