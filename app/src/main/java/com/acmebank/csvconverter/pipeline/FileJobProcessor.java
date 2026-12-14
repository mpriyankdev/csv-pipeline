package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.domain.ConversionReport;
import com.acmebank.csvconverter.domain.ConversionStatus;
import com.acmebank.csvconverter.domain.TransactionFileConverter;
import com.acmebank.csvconverter.pipeline.JobOutcome.Outputs;
import com.acmebank.csvconverter.s3.S3ObjectRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Processes one incoming file exactly once in effect, although SQS delivers at least once and an invocation
 * can die at any line (FR5–FR9, NFR2; ADR 0010):
 * <pre>
 *  1 CLAIM     JobStore.claim                     AlreadyFinal -> only finish steps 5–6; elsewhere -> retry later
 *  2 CONVERT   open source (If-Match ETag) -> converter -> streaming uploads (not yet visible)
 *  3 FILE      copy source to archive/ or failed/ (If-Match): fails if the source changed -> SUPERSEDED
 *              commit .psv / .rejected.csv, write failed/....error.json
 *  4 COMPLETE  JobStore.complete(attempt)         fenced: a taken-over (zombie) attempt stops here
 *  5 NOTIFY    publish result event, markNotified
 *  6 CLEAN UP  delete incoming source (If-Match)  last: the only step that cannot be repeated
 * </pre>
 * Steps 2–3 write the same bytes to the same keys on every attempt, so redoing them after a crash (or a
 * zombie finishing them late) is harmless. A crash before 4 redoes the job; after 4 only 5–6 are finished.
 * Errors release the claim so the SQS retry can take over at once; a hard kill leaves the lease to expire.
 */
public final class FileJobProcessor implements FileProcessor {

    private static final Logger log = LoggerFactory.getLogger(FileJobProcessor.class);

    static final String PSV_CONTENT_TYPE = "text/plain; charset=utf-8";
    static final String CSV_CONTENT_TYPE = "text/csv; charset=utf-8";
    static final String JSON_CONTENT_TYPE = "application/json; charset=utf-8";

    private final JobStore jobs;
    private final ObjectStore objects;
    private final ResultPublisher publisher;
    private final JobMetrics metrics;
    private final TransactionFileConverter converter;
    private final JsonMapper json;
    private final Clock clock;
    private final String outboundBucket;

    public FileJobProcessor(JobStore jobs, ObjectStore objects, ResultPublisher publisher, JobMetrics metrics,
                            TransactionFileConverter converter, JsonMapper json, Clock clock, String outboundBucket) {
        if (outboundBucket == null || outboundBucket.isBlank()) {
            throw new IllegalStateException("app.outbound-bucket (env OUTBOUND_BUCKET) must be set");
        }
        this.jobs = jobs;
        this.objects = objects;
        this.publisher = publisher;
        this.metrics = metrics;
        this.converter = converter;
        this.json = json;
        this.clock = clock;
        this.outboundBucket = outboundBucket;
    }

    /** Logging context keys (NFR4): every line logged while a file is processed carries them. */
    static final String MDC_JOB_ID = "jobId";
    static final String MDC_OBJECT_KEY = "objectKey";
    static final String MDC_ATTEMPT = "attempt";

    @Override
    public void process(IncomingFile file) {
        // Removed again on every exit (also exceptions): a warm Lambda reuses this thread for the next file.
        try (var jobId = MDC.putCloseable(MDC_JOB_ID, file.id().value());
             var objectKey = MDC.putCloseable(MDC_OBJECT_KEY, file.id().key())) {
            processWithContext(file);
        }
    }

    private void processWithContext(IncomingFile file) {
        Optional<OutputKeys> keys = OutputKeys.forIncoming(file);
        if (keys.isEmpty()) {
            // Not ours (the S3 notification filter should prevent this). Retrying would not help: skip.
            log.warn("Ignoring {}: not an incoming/**/*.csv object", file.source());
            return;
        }
        switch (jobs.claim(file.id())) {
            case ClaimResult.Claimed(int attempt) -> {
                try (var a = MDC.putCloseable(MDC_ATTEMPT, Integer.toString(attempt))) {
                    processClaimed(file, keys.get(), attempt);
                }
            }
            case ClaimResult.AlreadyFinal(JobRecord done) -> finishDuplicate(file, done);
            case ClaimResult.InProgressElsewhere(Instant leaseUntil) -> throw new RetryLaterException(file.id(), leaseUntil);
        }
    }

    private void processClaimed(IncomingFile file, OutputKeys keys, int attempt) {
        Instant claimed = clock.instant();
        JobOutcome outcome;
        try {
            outcome = convertAndFile(file, keys);
            jobs.complete(file.id(), attempt, outcome);
        } catch (ClaimLostException e) {
            // A newer attempt took over while we were slow; it finishes the job. Our writes were identical.
            log.warn("{}: stopping, the newer attempt finishes the job", e.getMessage());
            return;
        } catch (RuntimeException e) {
            releaseQuietly(file.id(), attempt, e);
            throw e;
        }
        Duration took = Duration.between(claimed, clock.instant());
        log.info("Converted {} (etag {}, attempt {}): status={} rows={} valid={} rejected={} durationMs={}{}",
                file.source(), file.id().etag(), attempt, outcome.status(), outcome.rowsRead(), outcome.rowsValid(),
                outcome.rowsRejected(), took.toMillis(),
                outcome.failureReason().map(r -> " reason=\"" + r + "\"").orElse(""));
        recordQuietly(outcome, took);
        // From here the job is final: a failure below is retried through the AlreadyFinal path.
        notifyOnce(jobs.find(file.id()).orElseThrow());
        cleanUpSource(file);
    }

    private JobOutcome convertAndFile(IncomingFile file, OutputKeys keys) {
        S3ObjectRef source = file.source();
        String etag = file.id().etag();
        Optional<InputStream> opened = objects.openIfUnchanged(source, etag);
        if (opened.isEmpty()) {
            return superseded("source was overwritten or deleted before processing");
        }
        S3ObjectRef ledgerRef = new S3ObjectRef(outboundBucket, keys.processed());
        S3ObjectRef rejectedRef = new S3ObjectRef(outboundBucket, keys.rejected());
        try (InputStream in = opened.get();
             ObjectStore.Upload ledger = objects.upload(ledgerRef, PSV_CONTENT_TYPE);
             ObjectStore.Upload rejected = objects.upload(rejectedRef, CSV_CONTENT_TYPE)) {

            ConversionReport report = converter.convert(in, ledger.stream(), rejected.stream());
            boolean failed = report.status() == ConversionStatus.FAILED;

            // The conditional copy is also the last "is the source still ours?" check before anything
            // becomes visible: if a newer upload replaced it, our outputs are aborted (closing the uploads).
            S3ObjectRef copy = new S3ObjectRef(source.bucket(), failed ? keys.failed() : keys.archived());
            if (!objects.copyIfUnchanged(source, etag, copy)) {
                return superseded("source was overwritten or deleted during processing");
            }
            Map<String, String> outputs = new TreeMap<>();
            outputs.put(failed ? Outputs.FAILED : Outputs.ARCHIVED, copy.toString());
            if (report.hasLedgerOutput()) {
                ledger.commit();
                outputs.put(Outputs.LEDGER, ledgerRef.toString());
            }
            if (report.hasRejectedOutput()) {
                rejected.commit();
                outputs.put(Outputs.REJECTED, rejectedRef.toString());
            }
            if (failed) {
                S3ObjectRef errorRef = new S3ObjectRef(source.bucket(), keys.error());
                writeErrorFile(errorRef, file, report, outputs);
                outputs.put(Outputs.ERROR, errorRef.toString());
            }
            return new JobOutcome(JobStatus.valueOf(report.status().name()), report.rowsRead(), report.rowsValid(),
                    report.rowsRejected(), report.failureReason(), outputs);
        } catch (IOException e) {
            throw new UncheckedIOException("I/O error while processing " + source, e);
        }
    }

    /** FR7: {@code <name>.error.json} next to the failed copy, for the partner-facing team. */
    private void writeErrorFile(S3ObjectRef target, IncomingFile file, ConversionReport report,
                                Map<String, String> outputs) throws IOException {
        ObjectNode error = json.createObjectNode();
        error.put("schemaVersion", 1);
        error.put("jobId", file.id().value());
        error.put("source", file.source().toString());
        error.put("status", JobStatus.FAILED.name());
        error.put("reason", report.failureReason().orElse("unknown"));
        error.put("rowsRead", report.rowsRead());
        error.put("rowsRejected", report.rowsRejected());
        if (outputs.containsKey(Outputs.REJECTED)) {
            error.put("rejectedRows", outputs.get(Outputs.REJECTED));
        }
        error.put("failedAt", clock.instant().toString());
        byte[] content = json.writerWithDefaultPrettyPrinter().writeValueAsBytes(error); // a few hundred bytes
        try (ObjectStore.Upload upload = objects.upload(target, JSON_CONTENT_TYPE)) {
            upload.stream().write(content);
            upload.commit();
        }
    }

    private void finishDuplicate(IncomingFile file, JobRecord done) {
        log.info("Skipping {} (etag {}): already {} - duplicate delivery or identical re-upload", file.source(),
                file.id().etag(), done.status());
        notifyOnce(done); // the earlier attempt may have died before publishing
        cleanUpSource(file);
    }

    private void notifyOnce(JobRecord done) {
        if (done.notified()) {
            return;
        }
        // At least once: a crash between these two lines publishes again on retry (consumers dedupe on jobId)
        publisher.publish(done);
        jobs.markNotified(done.id());
    }

    private void cleanUpSource(IncomingFile file) {
        if (!objects.deleteIfUnchanged(file.source(), file.id().etag())) {
            log.info("Leaving {} in place: it now holds a newer upload (its own event processes it)", file.source());
        }
    }

    /**
     * Metrics are best effort (ADR 0015): once a job is complete, a failed PutMetricData must not make SQS
     * redeliver the file. That would publish nothing new and cost a retry. The metric is lost; the job record and
     * the "Converted" log line above still say what happened. Called once per completed attempt: a duplicate
     * delivery (AlreadyFinal) is not new work and records nothing.
     */
    private void recordQuietly(JobOutcome outcome, Duration took) {
        try {
            metrics.record(outcome, took);
        } catch (RuntimeException e) {
            log.warn("Metrics not recorded ({}): the job itself is complete", e.toString());
        }
    }

    private void releaseQuietly(JobId id, int attempt, RuntimeException cause) {
        try {
            jobs.release(id, attempt);
        } catch (RuntimeException e) {
            cause.addSuppressed(e); // the lease then simply expires
        }
    }

    private static JobOutcome superseded(String reason) {
        return new JobOutcome(JobStatus.SUPERSEDED, 0, 0, 0, Optional.of(reason), Map.of());
    }
}
