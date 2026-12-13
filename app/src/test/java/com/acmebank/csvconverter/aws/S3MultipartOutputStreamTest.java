package com.acmebank.csvconverter.aws;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import static com.acmebank.csvconverter.aws.S3MultipartOutputStream.MIN_PART_SIZE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class S3MultipartOutputStreamTest {

    /** Records what reached "S3". Unimplemented S3Client methods throw UnsupportedOperationException. */
    static final class FakeS3 implements S3Client {
        final List<String> calls = new ArrayList<>();
        final List<Integer> partSizes = new ArrayList<>();
        final ByteArrayOutputStream content = new ByteArrayOutputStream();
        List<CompletedPart> completedParts;
        String contentType;
        boolean failUploadPart;

        @Override
        public PutObjectResponse putObject(PutObjectRequest request, RequestBody body) {
            calls.add("put");
            contentType = request.contentType();
            content.writeBytes(read(body));
            return PutObjectResponse.builder().build();
        }

        @Override
        public CreateMultipartUploadResponse createMultipartUpload(CreateMultipartUploadRequest request) {
            calls.add("create");
            contentType = request.contentType();
            return CreateMultipartUploadResponse.builder().uploadId("u-1").build();
        }

        @Override
        public UploadPartResponse uploadPart(UploadPartRequest request, RequestBody body) {
            if (failUploadPart) {
                throw S3Exception.builder().message("SlowDown").statusCode(503).build();
            }
            calls.add("part" + request.partNumber());
            byte[] bytes = read(body);
            partSizes.add(bytes.length);
            content.writeBytes(bytes);
            return UploadPartResponse.builder().eTag("etag-" + request.partNumber()).build();
        }

        @Override
        public CompleteMultipartUploadResponse completeMultipartUpload(CompleteMultipartUploadRequest request) {
            calls.add("complete");
            completedParts = request.multipartUpload().parts();
            for (int i = 0; i < partSizes.size() - 1; i++) { // S3's rule: every part but the last >= 5 MiB
                assertThat(partSizes.get(i)).isGreaterThanOrEqualTo(MIN_PART_SIZE);
            }
            return CompleteMultipartUploadResponse.builder().build();
        }

        @Override
        public AbortMultipartUploadResponse abortMultipartUpload(AbortMultipartUploadRequest request) {
            calls.add("abort");
            return AbortMultipartUploadResponse.builder().build();
        }

        @Override
        public String serviceName() {
            return "s3";
        }

        @Override
        public void close() {
        }

        private static byte[] read(RequestBody body) {
            try (var in = body.contentStreamProvider().newStream()) {
                return in.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private final FakeS3 s3 = new FakeS3();

    private S3MultipartOutputStream stream() {
        return new S3MultipartOutputStream(s3, "out", "processed/x.psv", "text/plain", MIN_PART_SIZE);
    }

    private static byte[] bytes(int n) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) {
            b[i] = (byte) (i * 31 + 7);
        }
        return b;
    }

    @Test
    void smallOutputIsASinglePut() throws IOException {
        var out = stream();
        out.write("hello\n".getBytes());

        assertThat(out.commit()).isEqualTo(6);

        assertThat(s3.calls).containsExactly("put");
        assertThat(s3.content.toString()).isEqualTo("hello\n");
        assertThat(s3.contentType).isEqualTo("text/plain");
        assertThat(out.isCommitted()).isTrue();
    }

    @Test
    void emptyOutputIsAnEmptyObject() throws IOException {
        var out = stream();

        assertThat(out.commit()).isZero();
        assertThat(s3.calls).containsExactly("put");
    }

    @Test
    void largeOutputIsUploadedInPartsWhileWriting() throws IOException {
        byte[] data = bytes(2 * MIN_PART_SIZE + 123);
        var out = stream();

        out.write(data, 0, MIN_PART_SIZE + 10); // first part goes out before commit: memory stays one part
        assertThat(s3.calls).containsExactly("create", "part1");

        out.write(data, MIN_PART_SIZE + 10, data.length - MIN_PART_SIZE - 10);
        assertThat(out.commit()).isEqualTo(data.length);

        assertThat(s3.calls).containsExactly("create", "part1", "part2", "part3", "complete");
        assertThat(s3.partSizes).containsExactly(MIN_PART_SIZE, MIN_PART_SIZE, 123);
        assertThat(s3.completedParts).extracting(CompletedPart::partNumber).containsExactly(1, 2, 3);
        assertThat(s3.completedParts).extracting(CompletedPart::eTag).containsExactly("etag-1", "etag-2", "etag-3");
        assertThat(s3.content.toByteArray()).isEqualTo(data);
    }

    @Test
    void exactMultipleOfThePartSizeHasNoEmptyLastPart() throws IOException {
        var out = stream();
        out.write(bytes(MIN_PART_SIZE));

        out.commit();

        assertThat(s3.calls).containsExactly("create", "part1", "complete");
    }

    @Test
    void singleByteWritesFillPartsToo() throws IOException {
        var out = stream();
        for (int i = 0; i < MIN_PART_SIZE + 1; i++) {
            out.write(i);
        }
        out.commit();

        assertThat(s3.partSizes).containsExactly(MIN_PART_SIZE, 1);
    }

    @Test
    void abortBeforeAnyPartSendsNothing() throws IOException {
        var out = stream();
        out.write("half a file".getBytes());

        out.abort();

        assertThat(s3.calls).isEmpty();
    }

    @Test
    void abortAfterPartsAbortsTheMultipartUpload() throws IOException {
        var out = stream();
        out.write(bytes(MIN_PART_SIZE + 1));

        out.abort();
        out.abort(); // idempotent

        assertThat(s3.calls).containsExactly("create", "part1", "abort");
    }

    @Test
    void closeWithoutCommitAborts() throws IOException {
        try (var out = stream()) {
            out.write(bytes(MIN_PART_SIZE));
        }
        assertThat(s3.calls).containsExactly("create", "part1", "abort");
    }

    @Test
    void closeAfterCommitIsHarmless() throws IOException {
        try (var out = stream()) {
            out.write(1);
            out.commit();
        }
        assertThat(s3.calls).containsExactly("put");
    }

    @Test
    void failedPartAbortsAndSurfacesAsIOException() throws IOException {
        var out = stream();
        out.write(bytes(MIN_PART_SIZE - 1));
        s3.failUploadPart = true;

        assertThatThrownBy(() -> out.write(new byte[]{1, 2})).isInstanceOf(IOException.class)
                .hasMessageContaining("part 1");
        assertThat(s3.calls).containsExactly("create", "abort");
        assertThatThrownBy(out::commit).isInstanceOf(IOException.class).hasMessageContaining("already aborted");
    }

    @Test
    void writingAfterCommitIsAnError() throws IOException {
        var out = stream();
        out.commit();

        assertThatThrownBy(() -> out.write(1)).isInstanceOf(IOException.class).hasMessageContaining("already committed");
    }

    @Test
    void rejectsPartsBelowTheS3Minimum() {
        assertThatThrownBy(() -> new S3MultipartOutputStream(s3, "b", "k", "t", MIN_PART_SIZE - 1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
