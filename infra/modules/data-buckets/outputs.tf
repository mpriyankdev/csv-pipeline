output "inbound_bucket" {
  value = aws_s3_bucket.inbound.bucket
}

output "inbound_bucket_id" {
  value = aws_s3_bucket.inbound.id
}

output "inbound_bucket_arn" {
  value = aws_s3_bucket.inbound.arn
}

output "outbound_bucket" {
  value = aws_s3_bucket.outbound.bucket
}

output "outbound_bucket_arn" {
  value = aws_s3_bucket.outbound.arn
}
