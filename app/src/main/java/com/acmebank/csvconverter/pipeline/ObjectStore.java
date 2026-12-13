package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.s3.S3ObjectRef;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Optional;

/**
 * The object storage operations the job lifecycle needs (ADR 0010). Every operation on the SOURCE file is
 * conditional on its ETag: if the partner overwrote it meanwhile, the new content belongs to a new job (with
 * its own event) and must be neither processed, archived nor deleted under the old job's identity.
 */
public interface ObjectStore {

    /**
     * Opens the object for streaming, only if it still has this ETag.
     *
     * @return empty if it was overwritten (other ETag) or deleted since the event was sent
     */
    Optional<InputStream> openIfUnchanged(S3ObjectRef source, String etag);

    /** Starts a streaming upload; nothing is visible until {@link Upload#commit()}. */
    Upload upload(S3ObjectRef target, String contentType);

    /**
     * Server-side copy, only if the source still has this ETag. Overwrites the target.
     *
     * @return false if the source was overwritten or deleted
     */
    boolean copyIfUnchanged(S3ObjectRef source, String etag, S3ObjectRef target);

    /**
     * Deletes the object only if it still has this ETag, so a newer upload under the same key survives.
     *
     * @return true if deleted or already gone; false if it now has other content
     */
    boolean deleteIfUnchanged(S3ObjectRef object, String etag);

    /** An all-or-nothing upload: {@link #close()} without {@link #commit()} discards it. */
    interface Upload extends AutoCloseable {

        OutputStream stream();

        /** @return the object size in bytes */
        long commit() throws IOException;

        void abort();

        /** Aborts unless committed. */
        @Override
        void close();
    }
}
