package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.JobMetrics;
import com.acmebank.csvconverter.pipeline.JobMetricsContract;
import com.acmebank.csvconverter.pipeline.JobOutcome;
import com.acmebank.csvconverter.pipeline.JobStatus;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.Datapoint;
import software.amazon.awssdk.services.cloudwatch.model.Statistic;
import software.amazon.awssdk.services.cloudwatch.model.StandardUnit;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** CloudWatchJobMetrics against CloudWatch on Floci: the full JobMetrics contract, plus units and namespace. */
class CloudWatchJobMetricsIT extends JobMetricsContract {

    private static final String NAMESPACE = "IT/CsvConverter";
    private static final CloudWatchClient CLOUD_WATCH = FlociContainer.cloudWatch();

    @Override
    protected JobMetrics createMetrics(String functionName) {
        return new CloudWatchJobMetrics(CLOUD_WATCH, NAMESPACE, functionName);
    }

    @Override
    protected Optional<Double> sum(String functionName, String metricName) {
        List<Datapoint> points = datapoints(functionName, metricName);
        return points.isEmpty() ? Optional.empty()
                : Optional.of(points.stream().mapToDouble(Datapoint::sum).sum());
    }

    private static List<Datapoint> datapoints(String functionName, String metricName) {
        Instant now = Instant.now();
        return CLOUD_WATCH.getMetricStatistics(b -> b.namespace(NAMESPACE).metricName(metricName)
                .dimensions(d -> d.name(CloudWatchJobMetrics.FUNCTION_NAME_DIMENSION).value(functionName))
                .startTime(now.minus(Duration.ofMinutes(10))).endTime(now.plus(Duration.ofMinutes(5)))
                .period(60).statistics(Statistic.SUM)).datapoints();
    }

    @Test
    void durationIsInMillisecondsAndCountsAreCounts() {
        String functionName = "fn-units-" + System.nanoTime();
        new CloudWatchJobMetrics(CLOUD_WATCH, NAMESPACE, functionName).record(
                new JobOutcome(JobStatus.SUCCEEDED, 1, 1, 0, Optional.empty(), Map.of()), Duration.ofMillis(7));

        assertThat(datapoints(functionName, JobMetrics.DURATION_MS)).extracting(Datapoint::unit)
                .containsOnly(StandardUnit.MILLISECONDS);
        assertThat(datapoints(functionName, JobMetrics.ROWS_PROCESSED)).extracting(Datapoint::unit)
                .containsOnly(StandardUnit.COUNT);
    }
}
