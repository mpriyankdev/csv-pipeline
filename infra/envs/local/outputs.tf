# Read by scripts/smoke-local.sh, scripts/large-file-local.sh and (Phase 7) the CD pipeline: keep the names.

output "inbound_bucket" {
  value = module.data_buckets.inbound_bucket
}

output "outbound_bucket" {
  value = module.data_buckets.outbound_bucket
}

output "file_events_queue_url" {
  value = module.file_event_queue.queue_url
}

output "file_events_dlq_url" {
  value = module.file_event_queue.dlq_url
}

output "function_name" {
  value = module.converter_lambda.function_name
}

output "image_uri" {
  value = module.converter_lambda.image_uri
}

output "jobs_table" {
  value = module.job_reporting.table_name
}

output "results_topic_arn" {
  value = module.job_reporting.topic_arn
}

output "results_audit_queue_url" {
  value = module.job_reporting.audit_queue_url
}

output "ops_alerts_topic_arn" {
  value = module.operations_alarms.topic_arn
}

output "ops_alerts_queue_url" {
  value = module.operations_alarms.alert_queue_url
}

output "alarm_names" {
  value = module.operations_alarms.alarm_names
}
