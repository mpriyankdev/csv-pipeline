package com.acmebank.csvconverter.pipeline;

import java.util.Optional;

/**
 * Naming rules for output objects (requirements FR2):
 * {@code incoming/<path>/<name>.csv} becomes {@code processed/<path>/<name>.psv}.
 */
public final class OutputKeys {

    static final String INCOMING = "incoming/";
    static final String PROCESSED = "processed/";
    private static final String CSV = ".csv";
    private static final String PSV = ".psv";

    private OutputKeys() {
    }

    /** @return the output key, or empty if the key is not an {@code incoming/**}{@code /*.csv} file. */
    public static Optional<String> processedKey(String incomingKey) {
        if (!incomingKey.startsWith(INCOMING) || !incomingKey.toLowerCase().endsWith(CSV)
                || incomingKey.length() <= INCOMING.length() + CSV.length()) {
            return Optional.empty();
        }
        String relative = incomingKey.substring(INCOMING.length(), incomingKey.length() - CSV.length());
        return Optional.of(PROCESSED + relative + PSV);
    }
}
