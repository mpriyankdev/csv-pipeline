package com.acmebank.csvconverter.pipeline;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** In-memory {@link JobMetrics}; passes the same contract as the CloudWatch adapter. Not thread-safe. */
public final class InMemoryJobMetrics implements JobMetrics {

    /** One call to {@link #record}. */
    public record Recorded(JobOutcome outcome, Duration duration) {
    }

    private static final Map<String, Map<String, Double>> SUMS_BY_FUNCTION = new HashMap<>();

    private final String functionName;
    private final List<Recorded> recorded = new ArrayList<>();

    public InMemoryJobMetrics() {
        this("test-function");
    }

    public InMemoryJobMetrics(String functionName) {
        this.functionName = functionName;
    }

    @Override
    public void record(JobOutcome outcome, Duration duration) {
        recorded.add(new Recorded(outcome, duration));
        Map<String, Double> sums = SUMS_BY_FUNCTION.computeIfAbsent(functionName, f -> new HashMap<>());
        sums.merge(FILES_PROCESSED, 1.0, Double::sum);
        sums.merge(FILES_FAILED, outcome.status() == JobStatus.FAILED ? 1.0 : 0.0, Double::sum);
        sums.merge(ROWS_PROCESSED, (double) outcome.rowsRead(), Double::sum);
        sums.merge(ROWS_REJECTED, (double) outcome.rowsRejected(), Double::sum);
        sums.merge(DURATION_MS, (double) duration.toMillis(), Double::sum);
    }

    /** What the lifecycle recorded, in order. */
    public List<Recorded> recorded() {
        return List.copyOf(recorded);
    }

    static Optional<Double> sum(String functionName, String metricName) {
        return Optional.ofNullable(SUMS_BY_FUNCTION.getOrDefault(functionName, Map.of()).get(metricName));
    }
}
