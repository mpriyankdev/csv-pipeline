package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.ObjectStore;
import com.acmebank.csvconverter.s3.S3ObjectRef;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.InputStream;
import java.util.Optional;

/**
 * {@link ObjectStore} on S3. Source conditions use S3's HTTP preconditions ({@code If-Match},
 * {@code x-amz-copy-source-if-match}): S3 checks the ETag and performs the operation atomically, so there
 * is no window between "check" and "act". A failed precondition is HTTP 412.
 *
 * <p>Copies are single CopyObject calls, which S3 limits to 5 GB; input files are at most 1 GB (NFR1).
 */
public final class S3ObjectStore implements ObjectStore {

    private static final int PRECONDITION_FAILED = 412;
    private static final int NOT_FOUND = 404;

    private final S3Client s3;
    private final int partSize;

    public S3ObjectStore(S3Client s3) {
        this(s3, S3MultipartOutputStream.DEFAULT_PART_SIZE);
    }

    public S3ObjectStore(S3Client s3, int partSize) {
        this.s3 = s3;
        this.partSize = partSize;
    }

    @Override
    public Optional<InputStream> openIfUnchanged(S3ObjectRef source, String etag) {
        try {
            return Optional.of(s3.getObject(b -> b.bucket(source.bucket()).key(source.key()).ifMatch(quoted(etag))));
        } catch (S3Exception e) {
            if (e.statusCode() == PRECONDITION_FAILED || e.statusCode() == NOT_FOUND) {
                return Optional.empty();
            }
            throw e;
        }
    }

    @Override
    public Upload upload(S3ObjectRef target, String contentType) {
        return new S3MultipartOutputStream(s3, target.bucket(), target.key(), contentType, partSize);
    }

    @Override
    public boolean copyIfUnchanged(S3ObjectRef source, String etag, S3ObjectRef target) {
        try {
            s3.copyObject(b -> b.sourceBucket(source.bucket()).sourceKey(source.key())
                    .copySourceIfMatch(quoted(etag))
                    .destinationBucket(target.bucket()).destinationKey(target.key()));
            return true;
        } catch (S3Exception e) {
            if (e.statusCode() == PRECONDITION_FAILED || e.statusCode() == NOT_FOUND) {
                return false;
            }
            throw e;
        }
    }

    @Override
    public boolean deleteIfUnchanged(S3ObjectRef object, String etag) {
        try {
            s3.deleteObject(b -> b.bucket(object.bucket()).key(object.key()).ifMatch(quoted(etag)));
            return true;
        } catch (S3Exception e) {
            if (e.statusCode() == NOT_FOUND) {
                return true; // already gone: the goal of a delete is reached
            }
            if (e.statusCode() == PRECONDITION_FAILED) {
                return false;
            }
            throw e;
        }
    }

    /** HTTP entity tags are quoted; S3 event notifications send them bare. */
    private static String quoted(String etag) {
        return "\"" + etag.replace("\"", "") + "\"";
    }
}
