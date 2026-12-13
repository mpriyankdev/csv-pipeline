package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.s3.S3ObjectRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The behaviour every {@link ObjectStore} must have (ADR 0010). Each test overwrites or deletes the source
 * "behind the job's back" and checks that the old job can no longer read, archive or delete it. Run against
 * the in-memory fake (unit test) and S3 on Floci (integration test).
 */
public abstract class ObjectStoreContract {

    protected ObjectStore store;

    protected abstract ObjectStore createStore();

    protected abstract String bucket();

    /** Writes directly, bypassing the store (= the partner uploading). @return the ETag in any form S3 uses */
    protected abstract String rawPut(S3ObjectRef ref, String content);

    protected abstract Optional<String> rawRead(S3ObjectRef ref);

    protected abstract Optional<String> rawContentType(S3ObjectRef ref);

    protected abstract void rawDelete(S3ObjectRef ref);

    @BeforeEach
    void setUpStore() {
        store = createStore();
    }

    private S3ObjectRef ref(String prefix) {
        return new S3ObjectRef(bucket(), prefix + "/" + UUID.randomUUID() + ".csv");
    }

    private static String bare(String etag) {
        return etag.replace("\"", "");
    }

    @Test
    void opensAnUnchangedObject() throws IOException {
        S3ObjectRef src = ref("incoming");
        String etag = rawPut(src, "v1");

        try (InputStream in = store.openIfUnchanged(src, bare(etag)).orElseThrow()) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("v1");
        }
        try (InputStream in = store.openIfUnchanged(src, "\"" + bare(etag) + "\"").orElseThrow()) {
            assertThat(in.readAllBytes()).hasSize(2); // the quoted form works too
        }
    }

    @Test
    void doesNotOpenAnOverwrittenObject() {
        S3ObjectRef src = ref("incoming");
        String oldEtag = rawPut(src, "v1");
        rawPut(src, "v2 - corrected by the partner");

        assertThat(store.openIfUnchanged(src, bare(oldEtag))).isEmpty();
    }

    @Test
    void doesNotOpenADeletedObject() {
        S3ObjectRef src = ref("incoming");
        String etag = rawPut(src, "v1");
        rawDelete(src);

        assertThat(store.openIfUnchanged(src, bare(etag))).isEmpty();
    }

    @Test
    void copiesAnUnchangedObject() {
        S3ObjectRef src = ref("incoming");
        S3ObjectRef dst = ref("archive");
        String etag = rawPut(src, "v1");

        assertThat(store.copyIfUnchanged(src, bare(etag), dst)).isTrue();

        assertThat(rawRead(dst)).contains("v1");
        assertThat(rawRead(src)).contains("v1"); // a copy, not a move: the delete is a separate, later step
    }

    @Test
    void doesNotCopyAnOverwrittenObject() {
        S3ObjectRef src = ref("incoming");
        S3ObjectRef dst = ref("archive");
        String oldEtag = rawPut(src, "v1");
        rawPut(src, "v2");

        assertThat(store.copyIfUnchanged(src, bare(oldEtag), dst)).isFalse();
        assertThat(rawRead(dst)).isEmpty();
    }

    @Test
    void doesNotCopyADeletedObject() {
        S3ObjectRef src = ref("incoming");
        String etag = rawPut(src, "v1");
        rawDelete(src);

        assertThat(store.copyIfUnchanged(src, bare(etag), ref("archive"))).isFalse();
    }

    @Test
    void deletesAnUnchangedObject() {
        S3ObjectRef src = ref("incoming");
        String etag = rawPut(src, "v1");

        assertThat(store.deleteIfUnchanged(src, bare(etag))).isTrue();
        assertThat(rawRead(src)).isEmpty();
    }

    /** The case that loses data without the condition: a re-upload between archive and delete. */
    @Test
    void doesNotDeleteANewerUploadUnderTheSameKey() {
        S3ObjectRef src = ref("incoming");
        String oldEtag = rawPut(src, "v1");
        rawPut(src, "v2 - corrected by the partner");

        assertThat(store.deleteIfUnchanged(src, bare(oldEtag))).isFalse();
        assertThat(rawRead(src)).contains("v2 - corrected by the partner");
    }

    @Test
    void deletingAMissingObjectCountsAsDone() {
        S3ObjectRef src = ref("incoming");
        String etag = rawPut(src, "v1");
        rawDelete(src);

        assertThat(store.deleteIfUnchanged(src, bare(etag))).isTrue();
    }

    @Test
    void identicalContentHasTheSameETag() {
        // FR8 relies on it: re-uploading the same bytes must be recognised as the same job
        assertThat(bare(rawPut(ref("incoming"), "same bytes"))).isEqualTo(bare(rawPut(ref("incoming"), "same bytes")));
    }

    @Test
    void uploadIsVisibleOnlyAfterCommit() throws IOException {
        S3ObjectRef dst = ref("failed");
        try (var upload = store.upload(dst, "application/json")) {
            upload.stream().write("{\"status\":\"FAILED\"}".getBytes(StandardCharsets.UTF_8));
            assertThat(rawRead(dst)).isEmpty();
            upload.commit();
        }

        assertThat(rawRead(dst)).contains("{\"status\":\"FAILED\"}");
        assertThat(rawContentType(dst)).contains("application/json");
    }

    /** Libraries close the streams they write to (Jackson does by default): that must not discard the upload. */
    @Test
    void closingTheStreamDoesNotDiscardTheUpload() throws IOException {
        S3ObjectRef dst = ref("failed");
        try (var upload = store.upload(dst, "application/json")) {
            var out = upload.stream();
            out.write("{}".getBytes(StandardCharsets.UTF_8));
            out.close();
            upload.commit();
        }

        assertThat(rawRead(dst)).contains("{}");
    }

    @Test
    void uploadClosedWithoutCommitLeavesNothing() throws IOException {
        S3ObjectRef dst = ref("processed");
        try (var upload = store.upload(dst, "text/plain")) {
            upload.stream().write(1);
        }

        assertThat(rawRead(dst)).isEmpty();
    }
}
