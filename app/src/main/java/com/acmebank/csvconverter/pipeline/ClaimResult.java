package com.acmebank.csvconverter.pipeline;

import java.time.Instant;

/** What {@link JobStore#claim} found. A sealed type: the caller's switch must handle every case. */
public sealed interface ClaimResult {

    /** This invocation owns the job. {@code attempt} is the fencing token to pass to complete/release. */
    record Claimed(int attempt) implements ClaimResult {
    }

    /** Processed before (duplicate delivery or identical re-upload): do not process again. */
    record AlreadyFinal(JobRecord record) implements ClaimResult {
    }

    /** Another invocation holds a valid lease: retry this message later. */
    record InProgressElsewhere(Instant leaseUntil) implements ClaimResult {
    }
}
