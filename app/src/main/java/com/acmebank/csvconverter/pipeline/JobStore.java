package com.acmebank.csvconverter.pipeline;

import java.util.Optional;

/**
 * Durable record of every file job, and the guard that makes processing happen once in effect although
 * SQS delivers at least once (FR5, FR8; ADR 0010). Every method is a single atomic conditional write, so
 * concurrent invocations cannot both win.
 *
 * <pre>
 *  claim ──► Claimed(attempt) ──► complete(attempt) ──► markNotified
 *    │            └── on error ──► release(attempt)      (lets a retry take over at once)
 *    ├─► AlreadyFinal          duplicate: do not process again
 *    └─► InProgressElsewhere   someone else holds the lease: retry later
 * </pre>
 */
public interface JobStore {

    /**
     * Creates the job as IN_PROGRESS with attempt 1, or takes it over (attempt + 1) if a previous attempt's
     * lease has expired.
     */
    ClaimResult claim(JobId id);

    /**
     * Records the final outcome, but only if {@code attempt} still owns the job (fencing).
     *
     * @throws ClaimLostException if a newer attempt took over or the job is already final
     */
    void complete(JobId id, int attempt, JobOutcome outcome);

    /** Ends the lease early after a failure, so the next delivery can take over without waiting. No-op if not owned. */
    void release(JobId id, int attempt);

    /** The result event has been published. */
    void markNotified(JobId id);

    Optional<JobRecord> find(JobId id);
}
