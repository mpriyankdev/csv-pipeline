# Operations alarms (NFR4, ADR 0015). Mocked provider: nothing is created, Floci is not needed.

mock_provider "aws" {
  mock_resource "aws_sns_topic" {
    defaults = { arn = "arn:aws:sns:us-east-1:123456789012:ops-alerts" }
  }
  mock_resource "aws_sqs_queue" {
    defaults = { arn = "arn:aws:sqs:us-east-1:123456789012:ops-alerts" }
  }
}

variables {
  function_name     = "csv-converter"
  dlq_name          = "file-events-dlq"
  metrics_namespace = "AcmeBank/CsvConverter"
}

run "every_alarm_notifies_when_it_fires_and_when_it_clears" {
  command = apply

  assert {
    condition = alltrue([for a in [aws_cloudwatch_metric_alarm.dlq_not_empty, aws_cloudwatch_metric_alarm.function_errors,
      aws_cloudwatch_metric_alarm.files_failed] :
      toset(a.alarm_actions) == toset([aws_sns_topic.ops.arn]) && toset(a.ok_actions) == toset([aws_sns_topic.ops.arn])
    ])
    error_message = "Every alarm must notify the ops topic on ALARM and on OK (an alert always gets its resolved)."
  }

  assert {
    condition = alltrue([for a in [aws_cloudwatch_metric_alarm.dlq_not_empty, aws_cloudwatch_metric_alarm.function_errors,
      aws_cloudwatch_metric_alarm.files_failed] :
      a.treat_missing_data == "notBreaching" && a.threshold == 0 && a.comparison_operator == "GreaterThanThreshold"
    ])
    error_message = "Alarms fire on the first occurrence (> 0); no data (no files, no errors) means fine."
  }
}

run "each_alarm_watches_the_right_thing" {
  command = apply

  assert {
    condition = (aws_cloudwatch_metric_alarm.dlq_not_empty.namespace == "AWS/SQS"
      && aws_cloudwatch_metric_alarm.dlq_not_empty.metric_name == "ApproximateNumberOfMessagesVisible"
    && aws_cloudwatch_metric_alarm.dlq_not_empty.dimensions.QueueName == "file-events-dlq")
    error_message = "The DLQ alarm must watch the visible messages of the file-events DLQ."
  }

  assert {
    condition = (aws_cloudwatch_metric_alarm.function_errors.namespace == "AWS/Lambda"
      && aws_cloudwatch_metric_alarm.function_errors.metric_name == "Errors"
    && aws_cloudwatch_metric_alarm.function_errors.dimensions.FunctionName == "csv-converter")
    error_message = "The errors alarm must watch the converter function's AWS/Lambda Errors."
  }

  assert {
    # The names the code sends (JobMetrics.FILES_FAILED, CloudWatchJobMetrics.FUNCTION_NAME_DIMENSION)
    condition = (aws_cloudwatch_metric_alarm.files_failed.namespace == "AcmeBank/CsvConverter"
      && aws_cloudwatch_metric_alarm.files_failed.metric_name == "FilesFailed"
    && aws_cloudwatch_metric_alarm.files_failed.dimensions.FunctionName == "csv-converter")
    error_message = "The failed-files alarm must watch the job metric FilesFailed of this function."
  }
}

run "no_subscribers_unless_asked" {
  command = apply

  assert {
    condition     = length(aws_sqs_queue.alerts) == 0 && length(aws_sns_topic_subscription.alerts_email) == 0
    error_message = "Without alert_queue_name or alert_emails the module must not subscribe anything."
  }
}

run "an_alert_queue_receives_only_from_the_ops_topic" {
  command = apply

  variables {
    alert_queue_name = "ops-alerts"
    alert_emails     = ["ops@example.com"]
  }

  assert {
    condition = (aws_sns_topic_subscription.alerts_queue[0].protocol == "sqs"
    && aws_sns_topic_subscription.alerts_queue[0].endpoint == aws_sqs_queue.alerts[0].arn)
    error_message = "The alert queue must be subscribed to the ops topic."
  }

  assert {
    condition = (jsondecode(aws_sqs_queue_policy.alerts[0].policy).Statement[0].Condition.ArnEquals["aws:SourceArn"]
    == aws_sns_topic.ops.arn)
    error_message = "Only the ops topic may send to the alert queue."
  }

  assert {
    condition     = aws_sqs_queue.alerts[0].sqs_managed_sse_enabled
    error_message = "The alert queue must be encrypted at rest."
  }

  assert {
    condition     = aws_sns_topic_subscription.alerts_email["ops@example.com"].protocol == "email"
    error_message = "Each alert email gets an email subscription."
  }
}

run "rejects_an_unsupported_period" {
  command = plan

  variables {
    period_seconds = 120
  }

  expect_failures = [var.period_seconds]
}
