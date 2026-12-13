package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.ObjectStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;
import software.amazon.awssdk.services.s3.model.CompletedPart;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Streams an S3 object of unknown size: bytes are buffered into parts (default 8 MiB) which are uploaded as
 * they fill, so memory is one part buffer whatever the object size (NFR1). See ADR 0011.
 *
 * <p>The object only becomes visible on {@link #commit()}. {@link #abort()}, or {@link #close()} without a
 * commit, discards everything: a half-written or rejected output never appears in the bucket. Closing is
 * deliberately NOT a commit, because "the stream ended" does not mean "the content is good".
 *
 * <p>Outputs smaller than one part are sent with a single PutObject (no multipart overhead). Not thread-safe.
 */
public final class S3MultipartOutputStream extends OutputStream implements ObjectStore.Upload {

    private static final Logger log = LoggerFactory.getLogger(S3MultipartOutputStream.class);

    /** S3's minimum size for every part except the last. */
    public static final int MIN_PART_SIZE = 5 * 1024 * 1024;
    public static final int DEFAULT_PART_SIZE = 8 * 1024 * 1024;

    private enum State { OPEN, COMMITTED, ABORTED }

    private final S3Client s3;
    private final String bucket;
    private final String key;
    private final String contentType;
    private final byte[] buffer;
    private final List<CompletedPart> parts = new ArrayList<>();
    private int filled;
    private long size;
    private String uploadId;
    private State state = State.OPEN;

    public S3MultipartOutputStream(S3Client s3, String bucket, String key, String contentType) {
        this(s3, bucket, key, contentType, DEFAULT_PART_SIZE);
    }

    public S3MultipartOutputStream(S3Client s3, String bucket, String key, String contentType, int partSize) {
        if (partSize < MIN_PART_SIZE) {
            throw new IllegalArgumentException("partSize must be >= " + MIN_PART_SIZE + " (S3 minimum)");
        }
        this.s3 = s3;
        this.bucket = bucket;
        this.key = key;
        this.contentType = contentType;
        this.buffer = new byte[partSize];
    }

    @Override
    public void write(int b) throws IOException {
        ensureOpen();
        buffer[filled++] = (byte) b;
        size++;
        if (filled == buffer.length) {
            uploadBufferAsPart();
        }
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        ensureOpen();
        while (len > 0) {
            int n = Math.min(len, buffer.length - filled);
            System.arraycopy(b, off, buffer, filled, n);
            filled += n;
            size += n;
            off += n;
            len -= n;
            if (filled == buffer.length) {
                uploadBufferAsPart();
            }
        }
    }

    /** No-op: S3 cannot take a part smaller than 5 MiB, so data is only sent when a part is full or on commit. */
    @Override
    public void flush() {
    }

    /**
     * The stream to hand to writers. Closing it does NOT abort: libraries close the streams they are given
     * (Jackson, Writers), and that must not throw the data away. Only {@link #close()} on the upload aborts.
     */
    @Override
    public OutputStream stream() {
        S3MultipartOutputStream upload = this;
        return new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                upload.write(b);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                upload.write(b, off, len);
            }

            @Override
            public void close() {
                // deliberately not upload.close(): see above
            }
        };
    }

    /**
     * Makes the object visible.
     *
     * @return the object size in bytes
     */
    @Override
    public long commit() throws IOException {
        ensureOpen();
        try {
            if (uploadId == null) {
                s3.putObject(b -> b.bucket(bucket).key(key).contentType(contentType),
                        RequestBody.fromInputStream(new ByteArrayInputStream(buffer, 0, filled), filled));
            } else {
                if (filled > 0) {
                    uploadBufferAsPart();
                }
                s3.completeMultipartUpload(b -> b.bucket(bucket).key(key).uploadId(uploadId)
                        .multipartUpload(m -> m.parts(parts)));
            }
            state = State.COMMITTED;
            return size;
        } catch (SdkException e) {
            abort();
            throw new IOException("Failed to commit s3://" + bucket + "/" + key, e);
        }
    }

    /** Discards everything written so far. Safe to call more than once; never throws. */
    @Override
    public void abort() {
        if (state != State.OPEN) {
            return;
        }
        state = State.ABORTED;
        if (uploadId != null) {
            try {
                s3.abortMultipartUpload(b -> b.bucket(bucket).key(key).uploadId(uploadId));
            } catch (SdkException e) {
                // the bucket's lifecycle rule removes incomplete uploads after 1 day
                log.warn("Could not abort multipart upload {} of s3://{}/{}", uploadId, bucket, key, e);
            }
        }
    }

    /** Without a prior {@link #commit()} this aborts: nothing becomes visible. */
    @Override
    public void close() {
        abort();
    }

    public boolean isCommitted() {
        return state == State.COMMITTED;
    }

    private void uploadBufferAsPart() throws IOException {
        try {
            if (uploadId == null) {
                uploadId = s3.createMultipartUpload(b -> b.bucket(bucket).key(key).contentType(contentType)
                        .checksumAlgorithm(ChecksumAlgorithm.CRC32)).uploadId();
            }
            int partNumber = parts.size() + 1;
            var response = s3.uploadPart(b -> b.bucket(bucket).key(key).uploadId(uploadId).partNumber(partNumber)
                            .checksumAlgorithm(ChecksumAlgorithm.CRC32),
                    RequestBody.fromInputStream(new ByteArrayInputStream(buffer, 0, filled), filled));
            parts.add(CompletedPart.builder().partNumber(partNumber).eTag(response.eTag())
                    .checksumCRC32(response.checksumCRC32()).build());
            filled = 0;
        } catch (SdkException e) {
            abort();
            throw new IOException("Failed to upload part " + (parts.size() + 1) + " of s3://" + bucket + "/" + key, e);
        }
    }

    private void ensureOpen() throws IOException {
        if (state != State.OPEN) {
            throw new IOException("Stream for s3://" + bucket + "/" + key + " is already " + state.name().toLowerCase());
        }
    }
}
