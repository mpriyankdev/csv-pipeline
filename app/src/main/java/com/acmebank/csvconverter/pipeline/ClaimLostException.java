package com.acmebank.csvconverter.pipeline;

/**
 * This invocation no longer owns the job: its lease expired and a newer attempt took over (or the job is
 * already final). The newer attempt is responsible from here; this one must stop without side effects.
 */
public final class ClaimLostException extends RuntimeException {

    public ClaimLostException(JobId id, int attempt) {
        super("Job " + id + ": attempt " + attempt + " no longer owns the job");
    }
}
