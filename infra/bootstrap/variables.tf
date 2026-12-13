variable "env" {
  description = "Environment name, e.g. local, dev, prod."
  type        = string
  default     = "local"
}

variable "region" {
  type    = string
  default = "us-east-1"
}

variable "aws_endpoint" {
  description = "AWS API endpoint override (Floci: http://localhost:4566). null = real AWS."
  type        = string
  default     = "http://localhost:4566"
}
