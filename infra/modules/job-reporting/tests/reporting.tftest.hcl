# Job table protection and result-event delivery (FR5, FR6, ADR 0005, 0012). Mocked provider.

# Computed ARNs get realistic values: the provider validates ARNs where they are consumed.
mock_provider "aws" {
  mock_resource "aws_sns_topic" {
    defaults = { arn = "arn:aws:sns:us-east-1:123456789012:file-processing-results" }
  }
  mock_resource "aws_sqs_queue" {
    defaults = { arn = "arn:aws:sqs:us-east-1:123456789012:results-audit" }
  }
}

run "job_table_is_protected_by_default" {
  command = apply

  assert {
    condition     = aws_dynamodb_table.jobs.deletion_protection_enabled
    error_message = "The job table (the audit trail) must be deletion-protected unless explicitly disabled."
  }

  assert {
    condition     = one(aws_dynamodb_table.jobs.point_in_time_recovery[*].enabled)
    error_message = "The job table must have point-in-time recovery."
  }

  assert {
    condition     = aws_dynamodb_table.jobs.hash_key == "jobId" && aws_dynamodb_table.jobs.billing_mode == "PAY_PER_REQUEST"
    error_message = "Key jobId (<bucket>/<key>#<etag>), on-demand billing (ADR 0005)."
  }
}

run "events_reach_the_audit_queue" {
  command = apply

  assert {
    condition = (aws_sns_topic_subscription.audit.protocol == "sqs"
    && aws_sns_topic_subscription.audit.endpoint == aws_sqs_queue.audit.arn)
    error_message = "The audit queue must be subscribed to the results topic."
  }

  assert {
    condition = alltrue([
      for s in jsondecode(aws_sqs_queue_policy.audit.policy).Statement :
      s.Condition.ArnEquals["aws:SourceArn"] == aws_sns_topic.results.arn
    ])
    error_message = "Only the results topic may send to the audit queue."
  }

  assert {
    condition     = aws_sqs_queue.audit.sqs_managed_sse_enabled
    error_message = "The audit queue must be encrypted at rest."
  }
}

run "local_can_switch_protection_off" {
  command = apply

  variables {
    deletion_protection = false
  }

  assert {
    condition     = !aws_dynamodb_table.jobs.deletion_protection_enabled
    error_message = "deletion_protection = false must reach the table."
  }
}
