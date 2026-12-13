# The partner-facing inbound bucket (incoming/, archive/, failed/) and the outbound bucket for the ledger
# (processed/, rejected/). ADR 0001, 0010.

resource "aws_s3_bucket" "inbound" {
  bucket        = var.inbound_bucket_name
  force_destroy = var.force_destroy
}

resource "aws_s3_bucket" "outbound" {
  bucket        = var.outbound_bucket_name
  force_destroy = var.force_destroy
}

# Incomplete multipart uploads are invisible but billed. Ours are aborted explicitly; this catches the ones
# left by a crash mid-upload (ours in outbound, partners' in inbound). ADR 0011.
resource "aws_s3_bucket_lifecycle_configuration" "abort_incomplete_uploads" {
  for_each = {
    inbound  = aws_s3_bucket.inbound.id
    outbound = aws_s3_bucket.outbound.id
  }
  bucket = each.value

  rule {
    id     = "abort-incomplete-multipart-uploads"
    status = "Enabled"
    filter {}
    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }
}

# ---------------------------------------------------------------- Security baseline (ADR 0012), both buckets
locals {
  # Only what the baseline needs (whole bucket objects would carry the provider's deprecated attributes)
  buckets = {
    inbound  = { id = aws_s3_bucket.inbound.id, arn = aws_s3_bucket.inbound.arn }
    outbound = { id = aws_s3_bucket.outbound.id, arn = aws_s3_bucket.outbound.arn }
  }
}

# ACLs off: access is decided by IAM and bucket policies only (also AWS's default for new buckets).
resource "aws_s3_bucket_ownership_controls" "this" {
  for_each = local.buckets
  bucket   = each.value.id
  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_public_access_block" "this" {
  for_each                = local.buckets
  bucket                  = each.value.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# SSE-S3. KMS (customer-managed keys, key policies) is deferred until there is a real account (ADR 0012).
#trivy:ignore:AWS-0132:exp:2027-06-30
resource "aws_s3_bucket_server_side_encryption_configuration" "this" {
  for_each = local.buckets
  bucket   = each.value.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

# Transaction data never travels unencrypted. (Floci does not enforce bucket policies: tests check this one.)
resource "aws_s3_bucket_policy" "tls_only" {
  for_each = local.buckets
  bucket   = each.value.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "DenyInsecureTransport"
      Effect    = "Deny"
      Principal = "*"
      Action    = "s3:*"
      Resource  = [each.value.arn, "${each.value.arn}/*"]
      Condition = { Bool = { "aws:SecureTransport" = "false" } }
    }]
  })
  depends_on = [aws_s3_bucket_public_access_block.this]
}
