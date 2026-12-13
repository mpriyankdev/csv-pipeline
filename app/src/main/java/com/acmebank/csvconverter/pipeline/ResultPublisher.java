package com.acmebank.csvconverter.pipeline;

/**
 * Publishes the result event of a finished job (FR6, ADR 0005). Delivery is at least once: the lifecycle
 * re-publishes if it crashed before recording {@code notified}, so consumers deduplicate on {@code jobId}.
 */
public interface ResultPublisher {

    /** @param job a job with a final status and outcome */
    void publish(JobRecord job);
}
