package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.domain.TransactionFileConverter;
import com.acmebank.csvconverter.s3.S3ObjectRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConvertingFileProcessorTest {

    static final String HEADER =
            "transaction_id,account_iban,booking_date,value_date,amount,currency,direction,counterparty_name,reference\n";
    static final String GOOD = "TX-0001-AB,DE89370400440532013000,2026-12-13,2026-12-13,1.00,EUR,CREDIT,,\n";
    static final String BAD = "TX-0002-AB,DE89370400440532013000,2026-12-13,2026-12-13,1.00,JPY,CREDIT,,\n";
    static final S3ObjectRef INPUT = new S3ObjectRef("in", "incoming/p1/2026-12-13/daily.csv");

    private final S3Client s3 = mock(S3Client.class);
    /** key -> uploaded content (read at upload time: the temp files are deleted afterwards) */
    private final Map<String, String> uploads = new LinkedHashMap<>();
    private final Map<String, String> contentTypes = new LinkedHashMap<>();
    private ConvertingFileProcessor processor;

    @BeforeEach
    void setUp() {
        processor = new ConvertingFileProcessor(s3, new TransactionFileConverter(), "out");
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(inv -> {
            PutObjectRequest request = inv.getArgument(0);
            RequestBody body = inv.getArgument(1);
            assertThat(request.bucket()).isEqualTo("out");
            try (var in = body.contentStreamProvider().newStream()) {
                uploads.put(request.key(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            contentTypes.put(request.key(), request.contentType());
            return PutObjectResponse.builder().build();
        });
    }

    private void givenInput(String content) {
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(
                GetObjectResponse.builder().build(),
                AbortableInputStream.create(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)))));
    }

    @Test
    void allValidUploadsOnlyTheLedgerFile() {
        givenInput(HEADER + GOOD);

        processor.process(INPUT);

        assertThat(uploads).containsOnlyKeys("processed/p1/2026-12-13/daily.psv");
        assertThat(uploads.get("processed/p1/2026-12-13/daily.psv")).endsWith("|EUR|CREDIT||\n");
        assertThat(contentTypes.get("processed/p1/2026-12-13/daily.psv")).isEqualTo("text/plain; charset=utf-8");
    }

    @Test
    void partialSuccessUploadsBothFiles() {
        givenInput(HEADER + GOOD + BAD);

        processor.process(INPUT);

        assertThat(uploads).containsOnlyKeys("processed/p1/2026-12-13/daily.psv", "rejected/p1/2026-12-13/daily.rejected.csv");
        assertThat(uploads.get("rejected/p1/2026-12-13/daily.rejected.csv")).contains("3,\"currency: must be one of");
        assertThat(contentTypes.get("rejected/p1/2026-12-13/daily.rejected.csv")).isEqualTo("text/csv; charset=utf-8");
    }

    @Test
    void noValidRowsUploadsOnlyTheRejectedFile() {
        givenInput(HEADER + BAD);

        processor.process(INPUT);

        assertThat(uploads).containsOnlyKeys("rejected/p1/2026-12-13/daily.rejected.csv");
    }

    @Test
    void invalidFileUploadsNothingAndIsNotAnError() {
        givenInput("not,a,valid,header\n1,2,3,4\n");

        processor.process(INPUT); // no exception: the message must not be retried

        assertThat(uploads).isEmpty();
    }

    @Test
    void ignoresObjectsOutsideIncoming() {
        processor.process(new S3ObjectRef("in", "archive/p1/daily.csv"));

        verify(s3, never()).getObject(any(GetObjectRequest.class));
    }

    @Test
    void s3ErrorsPropagateSoTheMessageIsRetriedAndTempFilesAreRemoved() throws IOException {
        givenInput(HEADER + GOOD);
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(S3Exception.builder().message("SlowDown").statusCode(503).build());
        long before = countTempFiles();

        assertThatThrownBy(() -> processor.process(INPUT)).isInstanceOf(S3Exception.class);

        assertThat(countTempFiles()).isEqualTo(before);
    }

    @Test
    void readErrorsPropagate() {
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(
                GetObjectResponse.builder().build(), AbortableInputStream.create(new java.io.InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("connection reset");
            }
        })));

        assertThatThrownBy(() -> processor.process(INPUT)).isInstanceOf(UncheckedIOException.class);
        assertThat(uploads).isEmpty();
    }

    @Test
    void requiresAnOutboundBucket() {
        assertThatThrownBy(() -> new ConvertingFileProcessor(s3, new TransactionFileConverter(), " "))
                .isInstanceOf(IllegalStateException.class);
    }

    private static long countTempFiles() throws IOException {
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.filter(p -> {
                String name = p.getFileName().toString();
                return name.startsWith("ledger-") || name.startsWith("rejected-");
            }).count();
        }
    }
}
