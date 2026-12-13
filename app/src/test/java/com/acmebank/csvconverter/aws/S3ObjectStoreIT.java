package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.ObjectStore;
import com.acmebank.csvconverter.pipeline.ObjectStoreContract;
import com.acmebank.csvconverter.s3.S3ObjectRef;
import org.junit.jupiter.api.BeforeAll;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

import java.util.Optional;

/** S3ObjectStore against S3 on Floci: the full ObjectStore contract, with S3's real ETag preconditions. */
class S3ObjectStoreIT extends ObjectStoreContract {

    private static final String BUCKET = "it-object-store";
    private static S3Client s3;

    @BeforeAll
    static void createBucket() {
        s3 = FlociContainer.s3();
        s3.createBucket(b -> b.bucket(BUCKET));
    }

    @Override
    protected ObjectStore createStore() {
        return new S3ObjectStore(s3);
    }

    @Override
    protected String bucket() {
        return BUCKET;
    }

    @Override
    protected String rawPut(S3ObjectRef ref, String content) {
        return s3.putObject(b -> b.bucket(ref.bucket()).key(ref.key()), RequestBody.fromString(content)).eTag();
    }

    @Override
    protected Optional<String> rawRead(S3ObjectRef ref) {
        try {
            return Optional.of(s3.getObjectAsBytes(b -> b.bucket(ref.bucket()).key(ref.key())).asUtf8String());
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        }
    }

    @Override
    protected Optional<String> rawContentType(S3ObjectRef ref) {
        return Optional.of(s3.headObject(b -> b.bucket(ref.bucket()).key(ref.key())).contentType());
    }

    @Override
    protected void rawDelete(S3ObjectRef ref) {
        s3.deleteObject(b -> b.bucket(ref.bucket()).key(ref.key()));
    }
}
