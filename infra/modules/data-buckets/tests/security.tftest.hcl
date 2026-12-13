# Security baseline of the data buckets (ADR 0012). Mocked provider: nothing is created.
# Floci enforces no bucket policies, so these assertions are the check.

mock_provider "aws" {}

variables {
  inbound_bucket_name  = "dev-acme-txn-inbound"
  outbound_bucket_name = "dev-acme-txn-outbound"
}

run "both_buckets_have_the_baseline" {
  command = apply

  assert {
    condition = (length(aws_s3_bucket_public_access_block.this) == 2 && alltrue([
      for b in aws_s3_bucket_public_access_block.this :
      b.block_public_acls && b.block_public_policy && b.ignore_public_acls && b.restrict_public_buckets
    ]))
    error_message = "Both buckets must block every form of public access."
  }

  assert {
    condition = (length(aws_s3_bucket_server_side_encryption_configuration.this) == 2 && alltrue(flatten([
      for c in aws_s3_bucket_server_side_encryption_configuration.this : [
        for r in c.rule : [for d in r.apply_server_side_encryption_by_default : d.sse_algorithm == "AES256"]
      ]
    ])))
    error_message = "Both buckets must encrypt at rest (SSE-S3)."
  }

  assert {
    condition = (length(aws_s3_bucket_ownership_controls.this) == 2 && alltrue([
      for c in aws_s3_bucket_ownership_controls.this : c.rule[0].object_ownership == "BucketOwnerEnforced"
    ]))
    error_message = "ACLs must be disabled (BucketOwnerEnforced) on both buckets."
  }

  assert {
    condition = (length(aws_s3_bucket_policy.tls_only) == 2 && alltrue([
      for p in aws_s3_bucket_policy.tls_only : anytrue([
        for s in jsondecode(p.policy).Statement :
        s.Effect == "Deny" && s.Action == "s3:*" && s.Condition.Bool["aws:SecureTransport"] == "false"
      ])
    ]))
    error_message = "Both buckets must deny any request not made over TLS."
  }

  assert {
    condition     = length(aws_s3_bucket_lifecycle_configuration.abort_incomplete_uploads) == 2
    error_message = "Both buckets must abort incomplete multipart uploads (ADR 0011)."
  }

  assert {
    condition     = !aws_s3_bucket.inbound.force_destroy && !aws_s3_bucket.outbound.force_destroy
    error_message = "force_destroy must be opt-in (local only)."
  }
}
