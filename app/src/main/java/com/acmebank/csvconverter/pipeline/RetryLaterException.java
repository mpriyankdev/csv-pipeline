package com.acmebank.csvconverter.pipeline;

import java.time.Instant;

/**
 * Another invocation is processing this job right now. Not an error: the SQS message is returned as failed so
 * it comes back after the visibility timeout, by which time the job is final (or its lease has expired).
 */
public final class RetryLaterException extends RuntimeException {

    public RetryLaterException(JobId id, Instant leaseUntil) {
        super("Job " + id + " is in progress elsewhere (lease until " + leaseUntil + "); retry later", null, false, false);
    }
}
