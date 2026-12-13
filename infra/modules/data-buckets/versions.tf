# Modules declare the providers they need but never configure them: the env root does (endpoints, region,
# tags), so the same module runs on Floci and real AWS (NFR7).
terraform {
  required_version = ">= 1.10"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.75"
    }
  }
}
