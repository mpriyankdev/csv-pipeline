package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.ObjectStore;
import com.acmebank.csvconverter.s3.S3ObjectRef;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The ETag conditions are the point of this adapter: each test overwrites or deletes the source "behind the
 * job's back" and checks that the old job can no longer read, archive or delete it.
 */
class S3ObjectStoreIT {

    private static final String BUCKET = "it-object-store";
    private static S3Client s3;
    private static ObjectStore store;

    @BeforeAll
    static void setUp() {
        s3 = FlociContainer.s3();
        s3.createBucket(b -> b.bucket(BUCKET));
        store = new S3ObjectStore(s3);
    }

    private static S3ObjectRef ref(String prefix) {
        return new S3ObjectRef(BUCKET, prefix + "/" + UUID.randomUUID() + ".csv");
    }

    /** @return the ETag as S3 returns it (quoted); the store must accept quoted and bare forms */
    private static String put(S3ObjectRef ref, String content) {
        return s3.putObject(b -> b.bucket(ref.bucket()).key(ref.key()), RequestBody.fromString(content)).eTag();
    }

    private static String read(S3ObjectRef ref) {
        return s3.getObjectAsBytes(b -> b.bucket(ref.bucket()).key(ref.key())).asUtf8String();
    }

    private static boolean exists(S3ObjectRef ref) {
        try {
            s3.headObject(b -> b.bucket(ref.bucket()).key(ref.key()));
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        }
    }

    private static String bare(String etag) {
        return etag.replace("\"", "");
    }

    @Test
    void opensAnUnchangedObject() throws IOException {
        S3ObjectRef src = ref("incoming");
        String etag = put(src, "v1");

        try (InputStream in = store.openIfUnchanged(src, bare(etag)).orElseThrow()) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("v1");
        }
        try (InputStream in = store.openIfUnchanged(src, etag).orElseThrow()) { // quoted form works too
            assertThat(in.readAllBytes()).hasSize(2);
        }
    }

    @Test
    void doesNotOpenAnOverwrittenObject() {
        S3ObjectRef src = ref("incoming");
        String oldEtag = put(src, "v1");
        put(src, "v2 - corrected by the partner");

        assertThat(store.openIfUnchanged(src, bare(oldEtag))).isEmpty();
    }

    @Test
    void doesNotOpenADeletedObject() {
        S3ObjectRef src = ref("incoming");
        String etag = put(src, "v1");
        s3.deleteObject(b -> b.bucket(BUCKET).key(src.key()));

        assertThat(store.openIfUnchanged(src, bare(etag))).isEmpty();
    }

    @Test
    void copiesAnUnchangedObject() {
        S3ObjectRef src = ref("incoming");
        S3ObjectRef dst = ref("archive");
        String etag = put(src, "v1");

        assertThat(store.copyIfUnchanged(src, bare(etag), dst)).isTrue();

        assertThat(read(dst)).isEqualTo("v1");
        assertThat(read(src)).isEqualTo("v1"); // a copy, not a move: the delete is a separate, later step
    }

    @Test
    void doesNotCopyAnOverwrittenObject() {
        S3ObjectRef src = ref("incoming");
        S3ObjectRef dst = ref("archive");
        String oldEtag = put(src, "v1");
        put(src, "v2");

        assertThat(store.copyIfUnchanged(src, bare(oldEtag), dst)).isFalse();
        assertThat(exists(dst)).isFalse();
    }

    @Test
    void doesNotCopyADeletedObject() {
        S3ObjectRef src = ref("incoming");
        String etag = put(src, "v1");
        s3.deleteObject(b -> b.bucket(BUCKET).key(src.key()));

        assertThat(store.copyIfUnchanged(src, bare(etag), ref("archive"))).isFalse();
    }

    @Test
    void deletesAnUnchangedObject() {
        S3ObjectRef src = ref("incoming");
        String etag = put(src, "v1");

        assertThat(store.deleteIfUnchanged(src, bare(etag))).isTrue();
        assertThat(exists(src)).isFalse();
    }

    /** The case that loses data without the condition: a re-upload between archive and delete. */
    @Test
    void doesNotDeleteANewerUploadUnderTheSameKey() {
        S3ObjectRef src = ref("incoming");
        String oldEtag = put(src, "v1");
        put(src, "v2 - corrected by the partner");

        assertThat(store.deleteIfUnchanged(src, bare(oldEtag))).isFalse();
        assertThat(read(src)).isEqualTo("v2 - corrected by the partner");
    }

    @Test
    void deletingAMissingObjectCountsAsDone() {
        S3ObjectRef src = ref("incoming");
        String etag = put(src, "v1");
        s3.deleteObject(b -> b.bucket(BUCKET).key(src.key()));

        assertThat(store.deleteIfUnchanged(src, bare(etag))).isTrue();
    }

    @Test
    void uploadIsVisibleOnlyAfterCommit() throws IOException {
        S3ObjectRef dst = ref("failed");
        try (var upload = store.upload(dst, "application/json")) {
            upload.stream().write("{\"status\":\"FAILED\"}".getBytes(StandardCharsets.UTF_8));
            assertThat(exists(dst)).isFalse();
            upload.commit();
        }

        assertThat(read(dst)).isEqualTo("{\"status\":\"FAILED\"}");
        assertThat(s3.headObject(b -> b.bucket(BUCKET).key(dst.key())).contentType()).isEqualTo("application/json");
    }

    @Test
    void uploadClosedWithoutCommitLeavesNothing() throws IOException {
        S3ObjectRef dst = ref("processed");
        try (var upload = store.upload(dst, "text/plain")) {
            upload.stream().write(1);
        }

        assertThat(exists(dst)).isFalse();
        assertThatThrownBy(() -> read(dst)).isInstanceOf(NoSuchKeyException.class);
    }
}
