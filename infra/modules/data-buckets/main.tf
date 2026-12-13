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
