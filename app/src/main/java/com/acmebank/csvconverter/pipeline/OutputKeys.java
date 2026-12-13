package com.acmebank.csvconverter.pipeline;

import java.time.ZoneOffset;
import java.util.Optional;

/**
 * Where everything about one incoming file goes (FR2, FR4, FR7, FR9; ADR 0010). For
 * {@code incoming/<path>/<name>.csv} with ETag {@code <etag>}, uploaded on {@code <date>} (UTC):
 * <pre>
 *   outbound  processed/&lt;path&gt;/&lt;name&gt;.psv
 *             rejected/&lt;path&gt;/&lt;name&gt;.rejected.csv
 *   inbound   archive/&lt;date&gt;/&lt;etag&gt;/&lt;path&gt;/&lt;name&gt;.csv
 *             failed/&lt;date&gt;/&lt;etag&gt;/&lt;path&gt;/&lt;name&gt;.csv  +  &lt;name&gt;.error.json
 * </pre>
 * Outputs keep the plain name: the latest version of a file is where downstream expects it. Archive and
 * failed copies are unique per content (date + ETag): a later file with the same name never overwrites the
 * audit copy of an earlier one.
 */
public record OutputKeys(String processed, String rejected, String archived, String failed, String error) {

    static final String INCOMING = "incoming/";
    private static final String CSV = ".csv";

    /** @return the keys, or empty if the file is not an {@code incoming/**}{@code /*.csv} object */
    public static Optional<OutputKeys> forIncoming(IncomingFile file) {
        String key = file.id().key();
        if (!key.startsWith(INCOMING) || !key.toLowerCase().endsWith(CSV)
                || key.length() <= INCOMING.length() + CSV.length()) {
            return Optional.empty();
        }
        String relative = key.substring(INCOMING.length(), key.length() - CSV.length());
        String auditPrefix = file.uploadedAt().atZone(ZoneOffset.UTC).toLocalDate() + "/" + file.id().etag() + "/";
        String original = key.substring(INCOMING.length()); // keeps the partner's own extension spelling
        return Optional.of(new OutputKeys(
                "processed/" + relative + ".psv",
                "rejected/" + relative + ".rejected.csv",
                "archive/" + auditPrefix + original,
                "failed/" + auditPrefix + original,
                "failed/" + auditPrefix + relative + ".error.json"));
    }
}
