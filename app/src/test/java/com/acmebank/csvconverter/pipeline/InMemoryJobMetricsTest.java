package com.acmebank.csvconverter.pipeline;

import java.util.Optional;

/** The fake used by lifecycle tests satisfies the JobMetrics contract. */
class InMemoryJobMetricsTest extends JobMetricsContract {

    @Override
    protected JobMetrics createMetrics(String functionName) {
        return new InMemoryJobMetrics(functionName);
    }

    @Override
    protected Optional<Double> sum(String functionName, String metricName) {
        return InMemoryJobMetrics.sum(functionName, metricName);
    }
}
