package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.s3.S3ObjectRef;

import java.time.Instant;
import java.util.Objects;

/**
 * One uploaded file as announced by its S3 event.
 *
 * @param uploadedAt the event's {@code eventTime}: identical on every redelivery of the event, so keys derived
 *                   from it (archive/, failed/) are the same on every attempt of the job
 */
public record IncomingFile(JobId id, Instant uploadedAt) {

    public IncomingFile {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(uploadedAt, "uploadedAt");
    }

    public S3ObjectRef source() {
        return new S3ObjectRef(id.bucket(), id.key());
    }
}
