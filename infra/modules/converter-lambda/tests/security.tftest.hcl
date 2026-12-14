# Least privilege and lifecycle settings of the converter Lambda (NFR8, ADR 0010, 0012).
# Mocked provider: an in-memory apply, nothing is created. Run: tofu -chdir=infra/modules/converter-lambda test
# Floci enforces no IAM, so these assertions are the only check before real AWS.

# Computed ARNs get realistic values: the provider validates ARNs where they are consumed.
mock_provider "aws" {
  mock_resource "aws_iam_role" {
    defaults = { arn = "arn:aws:iam::123456789012:role/csv-converter-lambda" }
  }
  mock_resource "aws_cloudwatch_log_group" {
    defaults = { arn = "arn:aws:logs:us-east-1:123456789012:log-group:/aws/lambda/csv-converter" }
  }
  mock_resource "aws_lambda_function" {
    defaults = { arn = "arn:aws:lambda:us-east-1:123456789012:function:csv-converter" }
  }
}

variables {
  image_uri            = "123456789012.dkr.ecr.us-east-1.amazonaws.com/csv-converter:abc123-20261213000000"
  event_queue_arn      = "arn:aws:sqs:us-east-1:123456789012:file-events"
  inbound_bucket_arn   = "arn:aws:s3:::dev-acme-txn-inbound"
  outbound_bucket_arn  = "arn:aws:s3:::dev-acme-txn-outbound"
  outbound_bucket_name = "dev-acme-txn-outbound"
  jobs_table_name      = "file-jobs"
  jobs_table_arn       = "arn:aws:dynamodb:us-east-1:123456789012:table/file-jobs"
  results_topic_arn    = "arn:aws:sns:us-east-1:123456789012:file-processing-results"

  dead_letter_queue_url = "https://sqs.us-east-1.amazonaws.com/123456789012/file-events-dlq"
  dead_letter_queue_arn = "arn:aws:sqs:us-east-1:123456789012:file-events-dlq"
}

run "iam_policy_is_least_privilege" {
  command = apply

  assert {
    condition     = alltrue([for s in jsondecode(aws_iam_role_policy.this.policy).Statement : s.Effect == "Allow"])
    error_message = "Only Allow statements are expected in the Lambda policy."
  }

  assert {
    condition = alltrue(flatten([
      for s in jsondecode(aws_iam_role_policy.this.policy).Statement : [
        for a in flatten([s.Action]) : !strcontains(a, "*")
      ]
    ]))
    error_message = "No wildcard actions (e.g. s3:*) in the Lambda policy."
  }

  assert {
    # One exception: PutMetricData has no resource-level permissions (AWS accepts only "*"). It is allowed
    # only alone in its statement and only with a namespace condition (asserted below).
    condition = alltrue(flatten([
      for s in jsondecode(aws_iam_role_policy.this.policy).Statement : [
        for r in flatten([s.Resource]) : r != "*" || (
          toset(flatten([s.Action])) == toset(["cloudwatch:PutMetricData"]) &&
          try(s.Condition.StringEquals["cloudwatch:namespace"], "") != ""
        )
      ]
    ]))
    error_message = "No statement may apply to all resources (\"*\"), except PutMetricData limited to a namespace."
  }

  assert {
    # The namespace the function may write to is the one it is told to write to.
    condition = one([
      for s in jsondecode(aws_iam_role_policy.this.policy).Statement : s.Condition.StringEquals["cloudwatch:namespace"]
      if contains(flatten([s.Action]), "cloudwatch:PutMetricData")
    ]) == aws_lambda_function.this.environment[0].variables.METRICS_NAMESPACE
    error_message = "The PutMetricData namespace condition must equal the function's METRICS_NAMESPACE."
  }

  assert {
    # The complete list: adding a permission must be a deliberate change to this test too.
    condition = toset(flatten([for s in jsondecode(aws_iam_role_policy.this.policy).Statement : s.Action])) == toset([
      "logs:CreateLogStream", "logs:PutLogEvents",
      "sqs:ReceiveMessage", "sqs:DeleteMessage", "sqs:GetQueueAttributes", "sqs:ChangeMessageVisibility",
      "s3:GetObject", "s3:DeleteObject", "s3:PutObject", "s3:AbortMultipartUpload",
      "dynamodb:GetItem", "dynamodb:PutItem", "dynamodb:UpdateItem",
      "sns:Publish",
      "cloudwatch:PutMetricData",
      "sqs:SendMessage",
    ])
    error_message = "The Lambda's actions differ from the reviewed list (NFR8)."
  }

  assert {
    # Poison messages (ADR 0016): the function may send to the DLQ, and to nothing else.
    condition = toset(flatten([
      for s in jsondecode(aws_iam_role_policy.this.policy).Statement : flatten([s.Resource])
      if contains(flatten([s.Action]), "sqs:SendMessage")
    ])) == toset(["arn:aws:sqs:us-east-1:123456789012:file-events-dlq"])
    error_message = "sqs:SendMessage must be limited to the file-events DLQ."
  }

  assert {
    condition     = aws_lambda_function.this.environment[0].variables.DEAD_LETTER_QUEUE_URL == var.dead_letter_queue_url
    error_message = "The function must be told the same DLQ that its permission allows."
  }

  assert {
    # S3 access only below the prefixes the lifecycle uses, never a whole bucket.
    condition = toset(flatten([
      for s in jsondecode(aws_iam_role_policy.this.policy).Statement : [
        for r in flatten([s.Resource]) : r if startswith(r, "arn:aws:s3:::")
      ]
      ])) == toset([
      "arn:aws:s3:::dev-acme-txn-inbound/incoming/*",
      "arn:aws:s3:::dev-acme-txn-inbound/archive/*",
      "arn:aws:s3:::dev-acme-txn-inbound/failed/*",
      "arn:aws:s3:::dev-acme-txn-outbound/processed/*",
      "arn:aws:s3:::dev-acme-txn-outbound/rejected/*",
    ])
    error_message = "S3 permissions must be limited to incoming/, archive/, failed/, processed/ and rejected/."
  }

  assert {
    # Deleting is only allowed on the partner's incoming files (FR9), never on outputs or audit copies.
    condition = alltrue([
      for s in jsondecode(aws_iam_role_policy.this.policy).Statement :
      s.Resource == "arn:aws:s3:::dev-acme-txn-inbound/incoming/*"
      if contains(flatten([s.Action]), "s3:DeleteObject")
    ])
    error_message = "s3:DeleteObject must be limited to incoming/."
  }
}

run "lifecycle_settings" {
  command = apply

  assert {
    condition     = aws_lambda_function.this.environment[0].variables.JOB_LEASE_SECONDS == tostring(aws_lambda_function.this.timeout + 30)
    error_message = "The job lease must be the function timeout + 30 s (ADR 0010)."
  }

  assert {
    condition     = !contains(keys(aws_lambda_function.this.environment[0].variables), "AWS_ENDPOINT_URL")
    error_message = "Without extra_environment the function must use the real AWS endpoints."
  }

  assert {
    condition = (aws_lambda_event_source_mapping.this.batch_size == 1
    && contains(aws_lambda_event_source_mapping.this.function_response_types, "ReportBatchItemFailures"))
    error_message = "One file per invocation, failed messages reported individually (ADR 0001)."
  }

  assert {
    condition     = aws_lambda_event_source_mapping.this.scaling_config[0].maximum_concurrency == 10
    error_message = "Concurrency is capped at the event source mapping (default 10), not by reserved concurrency."
  }

  assert {
    condition     = aws_cloudwatch_log_group.this.retention_in_days == 14
    error_message = "Logs must have a retention period."
  }
}

run "rejects_an_invalid_concurrency" {
  command = plan

  variables {
    max_concurrency = 1
  }

  expect_failures = [var.max_concurrency]
}

run "logs_are_structured_json" {
  command = apply

  assert {
    condition     = aws_lambda_function.this.environment[0].variables.LOGGING_STRUCTURED_FORMAT_CONSOLE == "ecs"
    error_message = "The function must log JSON (ECS) so Logs Insights can filter on jobId (NFR4, ADR 0015)."
  }
}

run "rejects_an_aws_metrics_namespace" {
  command = plan

  variables {
    metrics_namespace = "AWS/Lambda"
  }

  expect_failures = [var.metrics_namespace]
}
