package com.acmebank.csvconverter.pipeline;

import java.util.Optional;

/**
 * Where the outputs of one input file go in the outbound bucket (requirements FR2, FR4):
 * <pre>
 *   incoming/&lt;path&gt;/&lt;name&gt;.csv  ->  processed/&lt;path&gt;/&lt;name&gt;.psv
 *                                 ->  rejected/&lt;path&gt;/&lt;name&gt;.rejected.csv
 * </pre>
 */
public record OutputKeys(String processed, String rejected) {

    static final String INCOMING = "incoming/";
    private static final String CSV = ".csv";

    /** @return the output keys, or empty if the key is not an {@code incoming/**}{@code /*.csv} file */
    public static Optional<OutputKeys> forIncoming(String incomingKey) {
        if (!incomingKey.startsWith(INCOMING) || !incomingKey.toLowerCase().endsWith(CSV)
                || incomingKey.length() <= INCOMING.length() + CSV.length()) {
            return Optional.empty();
        }
        String relative = incomingKey.substring(INCOMING.length(), incomingKey.length() - CSV.length());
        return Optional.of(new OutputKeys("processed/" + relative + ".psv", "rejected/" + relative + ".rejected.csv"));
    }
}
