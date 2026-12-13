# Remote state in the account's own state bucket (created by infra/bootstrap with aws_endpoint = null and
# env = "dev"). Locking: S3-native lock file (ADR 0007). No Floci settings here.
terraform {
  backend "s3" {
    bucket       = "dev-acme-tfstate"
    key          = "envs/dev/terraform.tfstate"
    region       = "us-east-1"
    encrypt      = true
    use_lockfile = true
  }
}
