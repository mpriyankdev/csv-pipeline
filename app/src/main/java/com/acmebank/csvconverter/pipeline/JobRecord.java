package com.acmebank.csvconverter.pipeline;

import java.time.Instant;
import java.util.Optional;

/**
 * A row of the file-jobs table as the pipeline sees it.
 *
 * @param attempt     incremented on every claim; the fencing token for {@link JobStore#complete}
 * @param startedAt   start of the current (latest) attempt
 * @param leaseUntil  only while IN_PROGRESS
 * @param outcome     only once final
 * @param notified    the result event has been published (FR6)
 */
public record JobRecord(JobId id, JobStatus status, int attempt, Instant startedAt, Optional<Instant> leaseUntil,
                        Optional<Instant> finishedAt, Optional<JobOutcome> outcome, boolean notified) {
}
