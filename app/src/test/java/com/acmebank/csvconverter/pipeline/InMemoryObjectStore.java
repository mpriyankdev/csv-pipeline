package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.s3.S3ObjectRef;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * In-memory {@link ObjectStore} with S3's ETag semantics (ETag = MD5 of the content for single-part
 * objects), for fast lifecycle tests. Passes the same {@link ObjectStoreContract} as the S3 adapter.
 */
public final class InMemoryObjectStore implements ObjectStore {

    private record Stored(byte[] content, String etag, String contentType) {
    }

    private final Map<S3ObjectRef, Stored> objects = new HashMap<>();
    private int openUploads;

    /** Like a PutObject by the partner. @return the (bare) ETag */
    public synchronized String put(S3ObjectRef ref, byte[] content, String contentType) {
        String etag = md5(content);
        objects.put(ref, new Stored(content.clone(), etag, contentType));
        return etag;
    }

    public synchronized Optional<byte[]> read(S3ObjectRef ref) {
        return Optional.ofNullable(objects.get(ref)).map(s -> s.content().clone());
    }

    public synchronized Optional<String> contentType(S3ObjectRef ref) {
        return Optional.ofNullable(objects.get(ref)).map(Stored::contentType);
    }

    public synchronized void delete(S3ObjectRef ref) {
        objects.remove(ref);
    }

    /** Keys in a bucket, sorted, for assertions. */
    public synchronized List<String> keys(String bucket) {
        return objects.keySet().stream().filter(r -> r.bucket().equals(bucket)).map(S3ObjectRef::key).sorted().toList();
    }

    /** Uploads neither committed nor aborted (would be left to the bucket's lifecycle rule). */
    public synchronized int openUploads() {
        return openUploads;
    }

    @Override
    public synchronized Optional<InputStream> openIfUnchanged(S3ObjectRef source, String etag) {
        return current(source, etag).map(s -> new ByteArrayInputStream(s.content()));
    }

    @Override
    public synchronized Upload upload(S3ObjectRef target, String contentType) {
        openUploads++;
        return new MemoryUpload(target, contentType);
    }

    @Override
    public synchronized boolean copyIfUnchanged(S3ObjectRef source, String etag, S3ObjectRef target) {
        Optional<Stored> s = current(source, etag);
        s.ifPresent(stored -> objects.put(target, stored));
        return s.isPresent();
    }

    @Override
    public synchronized boolean deleteIfUnchanged(S3ObjectRef object, String etag) {
        Stored s = objects.get(object);
        if (s == null) {
            return true;
        }
        if (!s.etag().equals(bare(etag))) {
            return false;
        }
        objects.remove(object);
        return true;
    }

    private Optional<Stored> current(S3ObjectRef ref, String etag) {
        return Optional.ofNullable(objects.get(ref)).filter(s -> s.etag().equals(bare(etag)));
    }

    private synchronized void finished() {
        openUploads--;
    }

    private static String bare(String etag) {
        return etag.replace("\"", "");
    }

    private static String md5(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private final class MemoryUpload implements Upload {
        private final S3ObjectRef target;
        private final String contentType;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private boolean open = true;

        private MemoryUpload(S3ObjectRef target, String contentType) {
            this.target = target;
            this.contentType = contentType;
        }

        @Override
        public OutputStream stream() {
            return new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    check();
                    buffer.write(b);
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    check();
                    buffer.write(b, off, len);
                }
            };
        }

        @Override
        public long commit() throws IOException {
            check();
            open = false;
            put(target, buffer.toByteArray(), contentType);
            finished();
            return buffer.size();
        }

        @Override
        public void abort() {
            if (open) {
                open = false;
                finished();
            }
        }

        @Override
        public void close() {
            abort();
        }

        private void check() throws IOException {
            if (!open) {
                throw new IOException("upload of " + target + " is no longer open");
            }
        }
    }
}
