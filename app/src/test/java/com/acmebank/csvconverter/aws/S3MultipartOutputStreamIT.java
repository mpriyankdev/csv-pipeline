package com.acmebank.csvconverter.aws;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import static com.acmebank.csvconverter.aws.S3MultipartOutputStream.MIN_PART_SIZE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S3MultipartOutputStream against real S3 semantics (Floci): part limits, checksums, complete and abort. */
class S3MultipartOutputStreamIT {

    private static final String BUCKET = "it-multipart";
    private static S3Client s3;

    @BeforeAll
    static void createBucket() {
        s3 = FlociContainer.s3();
        s3.createBucket(b -> b.bucket(BUCKET));
    }

    private static String newKey() {
        return "processed/" + UUID.randomUUID() + ".psv";
    }

    @Test
    void multipartObjectArrivesIntactWithItsContentType() throws IOException {
        byte[] data = new byte[2 * MIN_PART_SIZE + 4321]; // 3 parts
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) ('a' + i % 26);
        }
        String key = newKey();

        try (var out = new S3MultipartOutputStream(s3, BUCKET, key, "text/plain; charset=utf-8", MIN_PART_SIZE)) {
            out.write(data);
            out.commit();
        }

        ResponseBytes<GetObjectResponse> stored = s3.getObjectAsBytes(b -> b.bucket(BUCKET).key(key));
        assertThat(sha256(stored.asByteArray())).isEqualTo(sha256(data));
        assertThat(stored.response().contentType()).isEqualTo("text/plain; charset=utf-8");
        assertThat(stored.response().contentLength()).isEqualTo(data.length);
    }

    @Test
    void smallObjectViaSinglePut() throws IOException {
        String key = newKey();
        try (var out = new S3MultipartOutputStream(s3, BUCKET, key, "text/csv")) {
            out.write("a|b\n".getBytes());
            out.commit();
        }

        assertThat(s3.getObjectAsBytes(b -> b.bucket(BUCKET).key(key)).asUtf8String()).isEqualTo("a|b\n");
    }

    @Test
    void abortedMultipartUploadLeavesNothingBehind() throws IOException {
        String key = newKey();
        try (var out = new S3MultipartOutputStream(s3, BUCKET, key, "text/plain", MIN_PART_SIZE)) {
            out.write(new byte[MIN_PART_SIZE + 1]); // one part already uploaded
            out.abort();
        }

        assertThatThrownBy(() -> s3.headObject(b -> b.bucket(BUCKET).key(key))).isInstanceOf(
                software.amazon.awssdk.services.s3.model.S3Exception.class);
        assertThatThrownBy(() -> s3.getObject(b -> b.bucket(BUCKET).key(key))).isInstanceOf(NoSuchKeyException.class);
        assertThat(s3.listMultipartUploads(b -> b.bucket(BUCKET)).uploads())
                .noneMatch(u -> u.key().equals(key));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
