package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.JobMetrics;
import com.acmebank.csvconverter.pipeline.JobOutcome;
import com.acmebank.csvconverter.pipeline.JobStatus;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.Dimension;
import software.amazon.awssdk.services.cloudwatch.model.MetricDatum;
import software.amazon.awssdk.services.cloudwatch.model.StandardUnit;

import java.time.Duration;
import java.util.List;

/**
 * Sends the job metrics with one {@code PutMetricData} call per file (ADR 0015) into the namespace OpenTofu
 * gives the function (the same value its IAM condition allows).
 *
 * <p>One dimension, {@code FunctionName} (Lambda sets {@code AWS_LAMBDA_FUNCTION_NAME}): deployments in one
 * account stay apart. Nothing per file (no key, no jobId): every distinct dimension value is a separate,
 * billed metric series. Per-file detail belongs in the logs and the job record.
 */
public final class CloudWatchJobMetrics implements JobMetrics {

    public static final String FUNCTION_NAME_DIMENSION = "FunctionName";

    private final CloudWatchClient cloudWatch;
    private final String namespace;
    private final Dimension function;

    public CloudWatchJobMetrics(CloudWatchClient cloudWatch, String namespace, String functionName) {
        this.cloudWatch = cloudWatch;
        this.namespace = namespace;
        this.function = Dimension.builder().name(FUNCTION_NAME_DIMENSION).value(functionName).build();
    }

    @Override
    public void record(JobOutcome outcome, Duration duration) {
        cloudWatch.putMetricData(b -> b.namespace(namespace).metricData(List.of(
                datum(FILES_PROCESSED, 1, StandardUnit.COUNT),
                datum(FILES_FAILED, outcome.status() == JobStatus.FAILED ? 1 : 0, StandardUnit.COUNT),
                datum(ROWS_PROCESSED, outcome.rowsRead(), StandardUnit.COUNT),
                datum(ROWS_REJECTED, outcome.rowsRejected(), StandardUnit.COUNT),
                datum(DURATION_MS, duration.toMillis(), StandardUnit.MILLISECONDS))));
    }

    private MetricDatum datum(String name, double value, StandardUnit unit) {
        return MetricDatum.builder().metricName(name).dimensions(function).value(value).unit(unit).build();
    }
}
