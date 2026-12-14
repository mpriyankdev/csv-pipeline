package com.acmebank.csvconverter.pipeline;

import java.time.Duration;

/**
 * Records the metrics of each file the lifecycle finishes (NFR4, ADR 0015).
 *
 * <p>The names are a contract: alarms and dashboards refer to them. Every record sends all five values, also
 * the zeros ({@code FilesFailed = 0}): an alarm on "failed files &gt; 0" then sees data every time a file is
 * processed, instead of "missing data" that it would have to guess about.
 *
 * <p>Recording is best effort: the lifecycle logs a failure here and carries on. A finished file is never
 * retried because a metric could not be sent; the job record in DynamoDB stays the source of truth.
 */
public interface JobMetrics {

    /** 1 per finished file, any status. */
    String FILES_PROCESSED = "FilesProcessed";
    /** 1 per file that ended FAILED (bad header, no valid rows, unreadable), else 0. */
    String FILES_FAILED = "FilesFailed";
    /** Data rows read (FR: valid + rejected). */
    String ROWS_PROCESSED = "RowsProcessed";
    /** Rows written to the rejected file. */
    String ROWS_REJECTED = "RowsRejected";
    /** Milliseconds from claiming the job to completing it, for this attempt. */
    String DURATION_MS = "DurationMs";

    /**
     * @param outcome  the final outcome of the job
     * @param duration how long this attempt took, claim to completion
     */
    void record(JobOutcome outcome, Duration duration);
}
