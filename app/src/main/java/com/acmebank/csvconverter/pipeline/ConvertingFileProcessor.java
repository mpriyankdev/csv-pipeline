package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.domain.ConversionReport;
import com.acmebank.csvconverter.domain.TransactionFileConverter;
import com.acmebank.csvconverter.s3.S3ObjectRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Converts one incoming file: streams it from S3 through {@link TransactionFileConverter} and uploads the
 * ledger file and/or the rejected file to the outbound bucket.
 *
 * <p>Phase 3 keeps the S3 side simple: outputs go to temporary files in Lambda's /tmp and are uploaded when
 * the conversion is finished (S3 needs the object size up front). Phase 4 replaces this with streaming
 * multipart uploads, moves the source to archive/ or failed/ (FR7, FR9) and adds idempotency (FR8).
 *
 * <p>A FAILED conversion is a business outcome, not an error: it is logged and the message is consumed
 * (retrying the same bytes cannot help). Exceptions (S3 unavailable, ...) propagate and the message is retried.
 */
@Component
public class ConvertingFileProcessor implements FileProcessor {

    private static final Logger log = LoggerFactory.getLogger(ConvertingFileProcessor.class);

    private final S3Client s3;
    private final TransactionFileConverter converter;
    private final String outboundBucket;

    public ConvertingFileProcessor(S3Client s3, TransactionFileConverter converter,
                                   @Value("${app.outbound-bucket}") String outboundBucket) {
        if (outboundBucket == null || outboundBucket.isBlank()) {
            throw new IllegalStateException("app.outbound-bucket (env OUTBOUND_BUCKET) must be set");
        }
        this.s3 = s3;
        this.converter = converter;
        this.outboundBucket = outboundBucket;
    }

    @Override
    public void process(S3ObjectRef input) {
        var keys = OutputKeys.forIncoming(input.key());
        if (keys.isEmpty()) {
            // Not ours (the S3 notification filter should prevent this). Retrying would not help: skip.
            log.warn("Ignoring {}: not an incoming/**/*.csv object", input);
            return;
        }

        Path ledgerFile = null;
        Path rejectedFile = null;
        try {
            ledgerFile = Files.createTempFile("ledger-", ".psv");
            rejectedFile = Files.createTempFile("rejected-", ".csv");

            ConversionReport report;
            try (InputStream in = s3.getObject(GetObjectRequest.builder().bucket(input.bucket()).key(input.key()).build());
                 OutputStream ledger = new BufferedOutputStream(Files.newOutputStream(ledgerFile));
                 OutputStream rejected = new BufferedOutputStream(Files.newOutputStream(rejectedFile))) {
                report = converter.convert(in, ledger, rejected);
            }

            if (report.hasLedgerOutput()) {
                upload(ledgerFile, keys.get().processed(), "text/plain; charset=utf-8");
            }
            if (report.hasRejectedOutput()) {
                upload(rejectedFile, keys.get().rejected(), "text/csv; charset=utf-8");
            }
            log.info("Converted {}: status={} rows={} valid={} rejected={}{}", input, report.status(),
                    report.rowsRead(), report.rowsValid(), report.rowsRejected(),
                    report.failureReason().map(r -> " reason=\"" + r + "\"").orElse(""));
        } catch (IOException e) {
            throw new UncheckedIOException("I/O error while converting " + input, e);
        } finally {
            deleteQuietly(ledgerFile);
            deleteQuietly(rejectedFile);
        }
    }

    private void upload(Path file, String key, String contentType) {
        s3.putObject(PutObjectRequest.builder().bucket(outboundBucket).key(key).contentType(contentType).build(),
                RequestBody.fromFile(file));
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Could not delete temporary file {}", file, e);
        }
    }
}
