# Remote state in S3 with S3-native locking (ADR 0007). The bucket is created by infra/bootstrap.
#
# No endpoint here on purpose: the S3 endpoint comes from the environment (AWS_ENDPOINT_URL or
# AWS_ENDPOINT_URL_S3), so the same file works from the laptop (http://localhost:4566) and from Jenkins
# (http://floci:4566). Backend blocks cannot use variables; what differs per environment lives in each
# env's own backend.tf.
terraform {
  backend "s3" {
    bucket       = "local-acme-tfstate"
    key          = "envs/local/terraform.tfstate"
    region       = "us-east-1"
    encrypt      = true
    use_lockfile = true # lock = a <key>.tflock object written with If-None-Match (no DynamoDB table needed)

    # Floci only: path-style addressing and no real AWS account/credential checks
    use_path_style              = true
    skip_credentials_validation = true
    skip_requesting_account_id  = true
    skip_metadata_api_check     = true
  }
}
