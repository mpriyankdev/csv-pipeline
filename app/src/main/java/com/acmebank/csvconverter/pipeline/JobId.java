package com.acmebank.csvconverter.pipeline;

import java.util.Objects;

/**
 * Identity of one processing job (ADR 0005): the same key with the same content (ETag) is the same job, so a
 * redelivered event or a re-upload of identical bytes is recognised (FR8), while a corrected file under the
 * same name is a new job.
 *
 * @param etag without the surrounding quotes S3 puts on ETag headers (S3 events send it without)
 */
public record JobId(String bucket, String key, String etag) {

    public JobId {
        Objects.requireNonNull(bucket, "bucket");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(etag, "etag");
        etag = etag.replace("\"", "");
        if (etag.isBlank()) {
            throw new IllegalArgumentException("etag must not be blank");
        }
    }

    /** {@code <bucket>/<key>#<etag>}, the DynamoDB partition key. */
    public String value() {
        return bucket + "/" + key + "#" + etag;
    }

    @Override
    public String toString() {
        return value();
    }
}
