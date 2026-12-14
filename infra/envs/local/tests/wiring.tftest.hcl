# Wiring rules of the local (Floci) environment. Mocked provider: nothing is created, Floci is not needed.

# Computed ARNs/URLs get realistic values: the provider validates ARNs where they are consumed.
mock_provider "aws" {
  mock_data "aws_ecr_repository" {
    defaults = { repository_url = "123456789012.dkr.ecr.us-east-1.amazonaws.com/csv-converter" }
  }
  mock_resource "aws_iam_role" {
    defaults = { arn = "arn:aws:iam::123456789012:role/csv-converter-lambda" }
  }
  mock_resource "aws_cloudwatch_log_group" {
    defaults = { arn = "arn:aws:logs:us-east-1:123456789012:log-group:/aws/lambda/csv-converter" }
  }
  mock_resource "aws_lambda_function" {
    defaults = { arn = "arn:aws:lambda:us-east-1:123456789012:function:csv-converter" }
  }
  mock_resource "aws_sns_topic" {
    defaults = { arn = "arn:aws:sns:us-east-1:123456789012:file-processing-results" }
  }
  mock_resource "aws_sqs_queue" {
    defaults = { arn = "arn:aws:sqs:us-east-1:123456789012:file-events" }
  }
  mock_resource "aws_s3_bucket" {
    defaults = { arn = "arn:aws:s3:::acme-txn-bucket" }
  }
}

variables {
  image_tag = "abc123def456-20261213000000"
}

run "local_specifics" {
  command = apply

  assert {
    condition     = module.converter_lambda.environment["AWS_ENDPOINT_URL"] == "http://floci:4566"
    error_message = "On Floci the Lambda must reach the emulator from inside its container."
  }

  assert {
    condition     = module.converter_lambda.environment["AWS_LAMBDA_INITIALIZATION_TYPE"] == "on-demand"
    error_message = "Floci must start the JVM the way AWS does (init type on-demand), or local measurements mislead."
  }

  assert {
    condition     = !module.job_reporting.deletion_protection
    error_message = "Local is throwaway: the job table must be destroyable."
  }
}

run "timeouts_lease_and_retries_fit_together" {
  command = apply

  assert {
    condition     = module.file_event_queue.visibility_timeout_seconds >= 6 * module.converter_lambda.timeout_seconds
    error_message = "Queue visibility timeout must be at least 6x the Lambda timeout (AWS guidance)."
  }

  assert {
    # A redelivered message must find the lease expired, so the retry can take over (ADR 0010).
    condition     = module.converter_lambda.job_lease_seconds < module.file_event_queue.visibility_timeout_seconds
    error_message = "The job lease must expire before the message becomes visible again."
  }

  assert {
    condition     = module.converter_lambda.job_lease_seconds > module.converter_lambda.timeout_seconds
    error_message = "The job lease must outlive the invocation holding it."
  }

  assert {
    condition     = module.file_event_queue.max_receive_count == 3
    error_message = "3 attempts, then DLQ (NFR3)."
  }
}

run "the_relations_hold_for_a_longer_timeout_too" {
  command = apply

  variables {
    lambda_timeout_seconds = 300
  }

  assert {
    condition = (module.file_event_queue.visibility_timeout_seconds == 1800
    && module.converter_lambda.job_lease_seconds == 330)
    error_message = "Visibility timeout and lease are derived from the Lambda timeout, not hard-coded."
  }
}

run "latest_is_never_a_valid_tag" {
  command = plan

  variables {
    image_tag = "latest"
  }

  expect_failures = [var.image_tag]
}


run "the_function_records_its_release" {
  command = apply

  variables {
    app_version = "0.1.42"
    app_git_sha = "0a9603c0adf0f8239971f30654f7031757edeb39"
  }

  assert {
    condition = (module.converter_lambda.tags["app.version"] == "0.1.42"
    && module.converter_lambda.tags["app.git-sha"] == "0a9603c0adf0f8239971f30654f7031757edeb39")
    error_message = "The function must carry the release it runs (NFR6; CD reads it to roll back)."
  }
}

run "an_unknown_release_is_marked_as_such" {
  command = apply

  assert {
    condition     = module.converter_lambda.tags["app.version"] == "unknown"
    error_message = "Without a release (e.g. deploy from a laptop without version), the tag must say so."
  }
}

run "alarms_watch_this_environment" {
  command = apply

  assert {
    condition = (module.operations_alarms.alarm_names == [
      "${module.converter_lambda.function_name}-dlq-not-empty",
      "${module.converter_lambda.function_name}-errors",
      "${module.converter_lambda.function_name}-files-failed",
    ])
    error_message = "The three operations alarms must exist for this environment's function."
  }

  assert {
    condition     = module.operations_alarms.alert_queue_url != null
    error_message = "Locally the ops alerts go to an SQS queue, so the smoke test can see them."
  }
}

run "sized_for_one_gigabyte_files" {
  command = plan

  assert {
    # NFR1, measured in Phase 9 (ADR 0016): 1 GB of minimal rows needs ~760 MiB and ~36 s on a full core.
    condition     = var.lambda_memory_mb >= 2048 && var.lambda_timeout_seconds >= 180
    error_message = "NFR1 sizing: at least 2048 MB (memory and CPU) and a 180 s timeout for 1 GB files (ADR 0016)."
  }
}
