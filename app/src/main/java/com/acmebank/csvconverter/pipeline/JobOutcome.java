package com.acmebank.csvconverter.pipeline;

import java.util.Map;
import java.util.Optional;

/**
 * The final result recorded by {@link JobStore#complete}.
 *
 * @param outputs where things went, e.g. {@code ledger -> s3://out/processed/...} (keys: see {@link Outputs})
 */
public record JobOutcome(JobStatus status, long rowsRead, long rowsValid, long rowsRejected,
                         Optional<String> failureReason, Map<String, String> outputs) {

    /** Names used in {@link #outputs()}, the job record and the result event. */
    public static final class Outputs {
        public static final String LEDGER = "ledger";
        public static final String REJECTED = "rejected";
        public static final String ARCHIVED = "archived";
        public static final String FAILED = "failed";
        public static final String ERROR = "error";

        private Outputs() {
        }
    }

    public JobOutcome {
        if (!status.isFinal()) {
            throw new IllegalArgumentException("an outcome needs a final status, not " + status);
        }
        outputs = Map.copyOf(outputs);
    }
}
