# Retry and dead-letter behaviour of the file-event queue (NFR3, ADR 0001, 0012). Mocked provider.

mock_provider "aws" {}

variables {
  queue_name                 = "file-events"
  source_bucket_id           = "dev-acme-txn-inbound"
  source_bucket_arn          = "arn:aws:s3:::dev-acme-txn-inbound"
  visibility_timeout_seconds = 360
}

run "dead_letter_setup" {
  command = apply

  assert {
    condition = (jsondecode(aws_sqs_queue.this.redrive_policy).maxReceiveCount == 3
    && jsondecode(aws_sqs_queue.this.redrive_policy).deadLetterTargetArn == aws_sqs_queue.dlq.arn)
    error_message = "3 attempts, then the message moves to this module's DLQ (NFR3)."
  }

  assert {
    condition = (jsondecode(aws_sqs_queue_redrive_allow_policy.dlq.redrive_allow_policy).redrivePermission == "byQueue"
    && jsondecode(aws_sqs_queue_redrive_allow_policy.dlq.redrive_allow_policy).sourceQueueArns == [aws_sqs_queue.this.arn])
    error_message = "Only the work queue may dead-letter into the DLQ."
  }

  assert {
    condition     = aws_sqs_queue.dlq.message_retention_seconds == 1209600
    error_message = "The DLQ keeps messages for the maximum 14 days: time to investigate and redrive."
  }

  assert {
    condition     = aws_sqs_queue.this.sqs_managed_sse_enabled && aws_sqs_queue.dlq.sqs_managed_sse_enabled
    error_message = "Both queues must be encrypted at rest."
  }
}

run "only_the_bucket_may_send" {
  command = apply

  assert {
    condition = alltrue([
      for s in jsondecode(aws_sqs_queue_policy.this.policy).Statement :
      s.Principal.Service == "s3.amazonaws.com" && s.Condition.ArnEquals["aws:SourceArn"] == "arn:aws:s3:::dev-acme-txn-inbound"
    ])
    error_message = "Only the inbound bucket may send to the queue."
  }

  assert {
    condition = (one(aws_s3_bucket_notification.this.queue).filter_prefix == "incoming/"
    && one(aws_s3_bucket_notification.this.queue).filter_suffix == ".csv")
    error_message = "Only incoming/*.csv uploads become work."
  }
}
