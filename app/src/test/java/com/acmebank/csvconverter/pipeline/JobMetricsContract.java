package com.acmebank.csvconverter.pipeline;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.acmebank.csvconverter.pipeline.JobMetrics.DURATION_MS;
import static com.acmebank.csvconverter.pipeline.JobMetrics.FILES_FAILED;
import static com.acmebank.csvconverter.pipeline.JobMetrics.FILES_PROCESSED;
import static com.acmebank.csvconverter.pipeline.JobMetrics.ROWS_PROCESSED;
import static com.acmebank.csvconverter.pipeline.JobMetrics.ROWS_REJECTED;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The behaviour every {@link JobMetrics} must have (ADR 0015). Run against the in-memory fake (unit test)
 * and against CloudWatch on Floci (integration test), like the other ports.
 */
public abstract class JobMetricsContract {

    private JobMetrics metrics;
    private String functionName;

    /** @param functionName the deployment the metrics belong to; unique per test, so tests do not mix */
    protected abstract JobMetrics createMetrics(String functionName);

    /** The sum of everything recorded for this metric and deployment so far (empty: nothing recorded). */
    protected abstract Optional<Double> sum(String functionName, String metricName);

    @BeforeEach
    void setUpMetrics() {
        functionName = "fn-" + UUID.randomUUID();
        metrics = createMetrics(functionName);
    }

    private static JobOutcome outcome(JobStatus status, long valid, long rejected) {
        return new JobOutcome(status, valid + rejected, valid, rejected,
                status == JobStatus.FAILED ? Optional.of("no valid rows") : Optional.empty(), Map.of());
    }

    private double sum(String metricName) {
        return sum(functionName, metricName).orElseThrow(() -> new AssertionError(metricName + " not recorded"));
    }

    @Test
    void aFinishedFileRecordsItsRowsAndDuration() {
        metrics.record(outcome(JobStatus.PARTIALLY_SUCCEEDED, 3, 5), Duration.ofMillis(1234));

        assertThat(sum(FILES_PROCESSED)).isEqualTo(1);
        assertThat(sum(ROWS_PROCESSED)).isEqualTo(8);
        assertThat(sum(ROWS_REJECTED)).isEqualTo(5);
        assertThat(sum(DURATION_MS)).isEqualTo(1234);
    }

    @Test
    void aFileThatDidNotFailStillRecordsZeroFailures() {
        // A zero is data: an alarm on FilesFailed > 0 sees "fine" instead of "missing data".
        metrics.record(outcome(JobStatus.SUCCEEDED, 2, 0), Duration.ofMillis(10));

        assertThat(sum(FILES_FAILED)).isZero();
        assertThat(sum(ROWS_REJECTED)).isZero();
    }

    @Test
    void aFailedFileCountsAsFailed() {
        metrics.record(outcome(JobStatus.FAILED, 0, 2), Duration.ofMillis(10));

        assertThat(sum(FILES_PROCESSED)).isEqualTo(1);
        assertThat(sum(FILES_FAILED)).isEqualTo(1);
    }

    @Test
    void recordsAddUp() {
        metrics.record(outcome(JobStatus.SUCCEEDED, 4, 0), Duration.ofMillis(100));
        metrics.record(outcome(JobStatus.FAILED, 0, 1), Duration.ofMillis(50));
        metrics.record(outcome(JobStatus.PARTIALLY_SUCCEEDED, 2, 3), Duration.ofMillis(25));

        assertThat(sum(FILES_PROCESSED)).isEqualTo(3);
        assertThat(sum(FILES_FAILED)).isEqualTo(1);
        assertThat(sum(ROWS_PROCESSED)).isEqualTo(10);
        assertThat(sum(ROWS_REJECTED)).isEqualTo(4);
        assertThat(sum(DURATION_MS)).isEqualTo(175);
    }

    @Test
    void deploymentsDoNotMix() {
        metrics.record(outcome(JobStatus.SUCCEEDED, 1, 0), Duration.ofMillis(1));

        assertThat(sum("fn-other-" + UUID.randomUUID(), FILES_PROCESSED)).isEmpty();
    }
}
