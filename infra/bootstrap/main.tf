# Bootstrap stack: resources that must exist BEFORE the application can be deployed.
#   - ECR repository: the image is pushed here before the Lambda that uses it can be created.
#   - (Phase 5) the S3 bucket that holds the remote state of the other stacks (ADR 0007).
# It has its own local state because it is created once and rarely changes.

terraform {
  required_version = ">= 1.10"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.75"
    }
  }
}

provider "aws" {
  region = var.region

  # Floci (local AWS emulator) when aws_endpoint is set; real AWS when it is null.
  skip_credentials_validation = var.aws_endpoint != null
  skip_requesting_account_id  = var.aws_endpoint != null
  skip_metadata_api_check     = var.aws_endpoint != null

  dynamic "endpoints" {
    for_each = var.aws_endpoint == null ? [] : [var.aws_endpoint]
    content {
      ecr = endpoints.value
      iam = endpoints.value
      sts = endpoints.value
    }
  }

  default_tags {
    tags = {
      project    = "csv-pipeline"
      env        = var.env
      managed-by = "opentofu"
    }
  }
}

resource "aws_ecr_repository" "app" {
  name                 = "csv-converter"
  image_tag_mutability = "IMMUTABLE" # a tag always means the same image (ADR 0008)
  force_delete         = var.env == "local"

  image_scanning_configuration {
    scan_on_push = true
  }
}
