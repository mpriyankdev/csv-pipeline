output "ecr_repository_url" {
  description = "Repository URL as the Lambda ImageUri expects it (on Floci: 000000000000.dkr.ecr.<region>.localhost:4566/csv-converter)."
  value       = aws_ecr_repository.app.repository_url
}

output "ecr_repository_name" {
  value = aws_ecr_repository.app.name
}

output "state_bucket" {
  description = "Remote state bucket for infra/envs/* (backend \"s3\", ADR 0007)."
  value       = aws_s3_bucket.tfstate.bucket
}
