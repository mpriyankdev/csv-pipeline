# Bootstrap stack: resources that must exist BEFORE the application can be deployed.
#   - ECR repository: the image is pushed here before the Lambda that uses it can be created.
#   - the S3 bucket that holds the remote state of the other stacks (ADR 0007).
# Its own state stays local: something has to create the first bucket (chicken and egg). It is created once
# and rarely changes; losing it is recoverable with `tofu import`.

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
  s3_use_path_style           = var.aws_endpoint != null # <bucket>.localhost does not resolve

  dynamic "endpoints" {
    for_each = var.aws_endpoint == null ? [] : [var.aws_endpoint]
    content {
      ecr = endpoints.value
      iam = endpoints.value
      s3  = endpoints.value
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

# ---------------------------------------------------------------- Remote state (ADR 0007)
resource "aws_s3_bucket" "tfstate" {
  bucket = "${var.env}-acme-tfstate"
  # Never force_destroy, not even locally: deleting state orphans every resource it tracks.

  lifecycle {
    prevent_destroy = true
  }
}

# Every apply writes a new version: a corrupted or wrongly migrated state can be restored (runbook).
resource "aws_s3_bucket_versioning" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id
  versioning_configuration {
    status = "Enabled"
  }
}

# State can contain secrets (none today, but e.g. generated passwords later): encrypted, never public.
# SSE-S3, not a customer-managed KMS key: KMS is deferred until there is a real account (ADR 0012, Phase 10).
#trivy:ignore:AWS-0132:exp:2027-06-30
resource "aws_s3_bucket_server_side_encryption_configuration" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_public_access_block" "tfstate" {
  bucket                  = aws_s3_bucket.tfstate.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# Old state versions are kept 90 days, then expire (the current version is never affected).
resource "aws_s3_bucket_lifecycle_configuration" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id
  rule {
    id     = "expire-old-state-versions"
    status = "Enabled"
    filter {}
    noncurrent_version_expiration {
      noncurrent_days = 90
    }
  }
  depends_on = [aws_s3_bucket_versioning.tfstate]
}

resource "aws_s3_bucket_policy" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "DenyInsecureTransport"
      Effect    = "Deny"
      Principal = "*"
      Action    = "s3:*"
      Resource  = [aws_s3_bucket.tfstate.arn, "${aws_s3_bucket.tfstate.arn}/*"]
      Condition = { Bool = { "aws:SecureTransport" = "false" } }
    }]
  })
  depends_on = [aws_s3_bucket_public_access_block.tfstate]
}
