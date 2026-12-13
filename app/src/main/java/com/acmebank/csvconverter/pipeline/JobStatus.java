package com.acmebank.csvconverter.pipeline;

/** Status of a job record in the file-jobs table. */
public enum JobStatus {
    /** Claimed by an invocation; valid until the lease expires. */
    IN_PROGRESS,
    SUCCEEDED,
    PARTIALLY_SUCCEEDED,
    FAILED,
    /** The object was overwritten (new ETag) before this event was processed; the new upload is its own job. */
    SUPERSEDED;

    public boolean isFinal() {
        return this != IN_PROGRESS;
    }
}
