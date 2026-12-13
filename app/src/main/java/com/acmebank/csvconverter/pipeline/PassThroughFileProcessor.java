package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.s3.S3ObjectRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Walking-skeleton processor (Phase 2): streams the input file unchanged to its output key in the
 * outbound bucket. It already has the shape of the real pipeline (stream in from S3, stream out to S3),
 * so it proves wiring, IAM and naming. Phase 3 replaces the copy with the CSV to pipe-delimited conversion.
 */
@Component
public class PassThroughFileProcessor implements FileProcessor {

    private static final Logger log = LoggerFactory.getLogger(PassThroughFileProcessor.class);

    private final S3Client s3;
    private final String outboundBucket;

    public PassThroughFileProcessor(S3Client s3, @Value("${app.outbound-bucket}") String outboundBucket) {
        if (outboundBucket == null || outboundBucket.isBlank()) {
            throw new IllegalStateException("app.outbound-bucket (env OUTBOUND_BUCKET) must be set");
        }
        this.s3 = s3;
        this.outboundBucket = outboundBucket;
    }

    @Override
    public void process(S3ObjectRef input) {
        var outputKey = OutputKeys.processedKey(input.key());
        if (outputKey.isEmpty()) {
            // Not ours (the S3 notification filter should prevent this). Retrying would not help: skip.
            log.warn("Ignoring {}: not an incoming/**/*.csv object", input);
            return;
        }
        var output = new S3ObjectRef(outboundBucket, outputKey.get());

        try (ResponseInputStream<GetObjectResponse> in = s3.getObject(b -> b.bucket(input.bucket()).key(input.key()))) {
            long length = in.response().contentLength();
            s3.putObject(b -> b.bucket(output.bucket()).key(output.key()).contentType("text/plain; charset=utf-8"),
                    RequestBody.fromInputStream(in, length));
            log.info("Copied {} -> {} ({} bytes)", input, output, length);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read " + input, e);
        }
    }
}
