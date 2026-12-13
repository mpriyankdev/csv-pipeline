# Phase 5 refactor (ADR 0012): the flat resources of Phases 2-4 moved into modules. These blocks tell
# OpenTofu "same object, new address", so the refactor plans as 0 add / 0 change / 0 destroy instead of
# destroying and recreating everything (the job table with all its records included).
# They can be removed once every state that used the old addresses has been applied (local: done in Phase 5).

moved {
  from = aws_s3_bucket.inbound
  to   = module.data_buckets.aws_s3_bucket.inbound
}
moved {
  from = aws_s3_bucket.outbound
  to   = module.data_buckets.aws_s3_bucket.outbound
}
moved {
  from = aws_s3_bucket_lifecycle_configuration.abort_incomplete_uploads
  to   = module.data_buckets.aws_s3_bucket_lifecycle_configuration.abort_incomplete_uploads
}

moved {
  from = aws_sqs_queue.file_events_dlq
  to   = module.file_event_queue.aws_sqs_queue.dlq
}
moved {
  from = aws_sqs_queue.file_events
  to   = module.file_event_queue.aws_sqs_queue.this
}
moved {
  from = aws_sqs_queue_policy.file_events
  to   = module.file_event_queue.aws_sqs_queue_policy.this
}
moved {
  from = aws_s3_bucket_notification.inbound
  to   = module.file_event_queue.aws_s3_bucket_notification.this
}

moved {
  from = aws_dynamodb_table.file_jobs
  to   = module.job_reporting.aws_dynamodb_table.jobs
}
moved {
  from = aws_sns_topic.results
  to   = module.job_reporting.aws_sns_topic.results
}
moved {
  from = aws_sqs_queue.results_audit
  to   = module.job_reporting.aws_sqs_queue.audit
}
moved {
  from = aws_sqs_queue_policy.results_audit
  to   = module.job_reporting.aws_sqs_queue_policy.audit
}
moved {
  from = aws_sns_topic_subscription.results_audit
  to   = module.job_reporting.aws_sns_topic_subscription.audit
}

moved {
  from = aws_cloudwatch_log_group.lambda
  to   = module.converter_lambda.aws_cloudwatch_log_group.this
}
moved {
  from = aws_iam_role.lambda
  to   = module.converter_lambda.aws_iam_role.this
}
moved {
  from = aws_iam_role_policy.lambda
  to   = module.converter_lambda.aws_iam_role_policy.this
}
moved {
  from = aws_lambda_function.app
  to   = module.converter_lambda.aws_lambda_function.this
}
moved {
  from = aws_lambda_event_source_mapping.file_events
  to   = module.converter_lambda.aws_lambda_event_source_mapping.this
}
