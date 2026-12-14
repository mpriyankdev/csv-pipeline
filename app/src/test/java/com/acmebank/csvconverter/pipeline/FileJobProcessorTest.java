package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.domain.TransactionFileConverter;
import com.acmebank.csvconverter.s3.S3ObjectRef;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The job lifecycle (ADR 0010) with in-memory fakes that pass the same contracts as the AWS adapters.
 * The point of these tests: whatever happens - duplicate delivery, re-upload, overwrite, a crash or kill at
 * any step - the end state after SQS redelivery is the same as after one clean run.
 */
class FileJobProcessorTest {

    private static final Duration LEASE = Duration.ofSeconds(90);
    private static final Duration SQS_VISIBILITY_TIMEOUT = Duration.ofMinutes(6);
    private static final Instant UPLOADED_AT = Instant.parse("2026-12-13T10:00:00Z");
    private static final String IN = "in";
    private static final String OUT = "out";
    private static final String KEY = "incoming/p1/daily.csv";

    private final MutableClock clock = new MutableClock(UPLOADED_AT.plusSeconds(1));
    private final InMemoryJobStore jobStore = new InMemoryJobStore(LEASE, clock);
    private final InMemoryObjectStore s3 = new InMemoryObjectStore();
    private final RecordingPublisher events = new RecordingPublisher();
    private final Faults faults = new Faults();
    private final InMemoryJobMetrics metrics = new InMemoryJobMetrics();
    private final JsonMapper json = JsonMapper.builder().build();
    private final FileJobProcessor processor = new FileJobProcessor(
            faults.wrap(JobStore.class, jobStore), faults.wrap(ObjectStore.class, s3),
            faults.wrap(ResultPublisher.class, events), faults.wrap(JobMetrics.class, metrics),
            new TransactionFileConverter(), json, clock, OUT);

    // ------------------------------------------------------------------ helpers

    private static byte[] golden(String path) {
        try (InputStream in = FileJobProcessorTest.class.getResourceAsStream("/golden/" + path)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The partner uploads; S3 sends an event for it. */
    private IncomingFile upload(String key, byte[] content) {
        String etag = s3.put(new S3ObjectRef(IN, key), content, "text/csv");
        return new IncomingFile(new JobId(IN, key, etag), UPLOADED_AT);
    }

    private IncomingFile upload(byte[] content) {
        return upload(KEY, content);
    }

    private byte[] object(String bucket, String key) {
        return s3.read(new S3ObjectRef(bucket, key)).orElseThrow(() -> new AssertionError("missing s3://" + bucket + "/" + key));
    }

    private boolean exists(String bucket, String key) {
        return s3.read(new S3ObjectRef(bucket, key)).isPresent();
    }

    private JobRecord job(IncomingFile file) {
        return jobStore.find(file.id()).orElseThrow();
    }

    private String auditPrefix(IncomingFile file) {
        return "2026-12-13/" + file.id().etag() + "/";
    }

    private void assertMixedFileFullyProcessed(IncomingFile file) {
        JobRecord job = job(file);
        assertThat(job.status()).isEqualTo(JobStatus.PARTIALLY_SUCCEEDED);
        assertThat(job.notified()).isTrue();
        assertThat(job.outcome().orElseThrow().rowsRead()).isEqualTo(8);
        assertThat(object(OUT, "processed/p1/daily.psv")).isEqualTo(golden("mixed/expected.psv"));
        assertThat(object(OUT, "rejected/p1/daily.rejected.csv")).isEqualTo(golden("mixed/expected.rejected.csv"));
        assertThat(object(IN, "archive/" + auditPrefix(file) + "p1/daily.csv")).isEqualTo(golden("mixed/input.csv"));
        assertThat(exists(IN, KEY)).as("source removed from incoming/").isFalse();
        assertThat(s3.keys(IN)).noneMatch(k -> k.startsWith("failed/"));
    }

    // ------------------------------------------------------------------ outcomes

    @Test
    void partiallyValidFileIsConvertedArchivedRecordedAndAnnounced() {
        IncomingFile file = upload(golden("mixed/input.csv"));

        processor.process(file);

        assertMixedFileFullyProcessed(file);
        JobRecord job = job(file);
        assertThat(job.attempt()).isEqualTo(1);
        assertThat(job.outcome().orElseThrow().outputs()).containsOnlyKeys("archived", "ledger", "rejected")
                .containsEntry("ledger", "s3://out/processed/p1/daily.psv");
        assertThat(events.published()).singleElement().satisfies(e -> {
            assertThat(e.id()).isEqualTo(file.id());
            assertThat(e.status()).isEqualTo(JobStatus.PARTIALLY_SUCCEEDED);
        });
        assertThat(s3.contentType(new S3ObjectRef(OUT, "processed/p1/daily.psv"))).contains("text/plain; charset=utf-8");
        assertThat(s3.contentType(new S3ObjectRef(OUT, "rejected/p1/daily.rejected.csv"))).contains("text/csv; charset=utf-8");
        assertThat(s3.openUploads()).isZero();
    }

    @Test
    void fullyValidFileHasNoRejectedFile() {
        IncomingFile file = upload(golden("reordered-header/input.csv"));

        processor.process(file);

        assertThat(job(file).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(object(OUT, "processed/p1/daily.psv")).isEqualTo(golden("reordered-header/expected.psv"));
        assertThat(s3.keys(OUT)).containsExactly("processed/p1/daily.psv");
        assertThat(job(file).outcome().orElseThrow().outputs()).containsOnlyKeys("archived", "ledger");
        assertThat(s3.openUploads()).isZero();
    }

    @Test
    void unprocessableFileMovesToFailedWithAnErrorFile() {
        IncomingFile file = upload("not,a,valid,header\n1,2,3,4\n".getBytes(StandardCharsets.UTF_8));

        processor.process(file);

        JobRecord job = job(file);
        assertThat(job.status()).isEqualTo(JobStatus.FAILED);
        assertThat(s3.keys(OUT)).as("no ledger output for a failed file").isEmpty();
        String failedPrefix = "failed/" + auditPrefix(file) + "p1/";
        assertThat(s3.keys(IN)).containsExactly(failedPrefix + "daily.csv", failedPrefix + "daily.error.json");
        assertThat(s3.contentType(new S3ObjectRef(IN, failedPrefix + "daily.error.json"))).contains("application/json; charset=utf-8");

        JsonNode error = json.readTree(object(IN, failedPrefix + "daily.error.json"));
        assertThat(error.path("status").asString()).isEqualTo("FAILED");
        assertThat(error.path("reason").asString()).startsWith("invalid header: missing columns");
        assertThat(error.path("jobId").asString()).isEqualTo(file.id().value());
        assertThat(error.path("source").asString()).isEqualTo("s3://in/" + KEY);
        assertThat(error.has("rejectedRows")).isFalse();

        assertThat(job.outcome().orElseThrow().outputs()).containsOnlyKeys("failed", "error");
        assertThat(events.published()).singleElement().extracting(JobRecord::status).isEqualTo(JobStatus.FAILED);
        assertThat(s3.openUploads()).isZero();
    }

    @Test
    void fileWithOnlyInvalidRowsFailsButKeepsItsRejectedRows() {
        IncomingFile file = upload(golden("all-rows-invalid/input.csv"));

        processor.process(file);

        assertThat(job(file).status()).isEqualTo(JobStatus.FAILED);
        assertThat(s3.keys(OUT)).containsExactly("rejected/p1/daily.rejected.csv");
        assertThat(object(OUT, "rejected/p1/daily.rejected.csv")).isEqualTo(golden("all-rows-invalid/expected.rejected.csv"));
        JsonNode error = json.readTree(object(IN, "failed/" + auditPrefix(file) + "p1/daily.error.json"));
        assertThat(error.path("reason").asString()).isEqualTo("no valid rows");
        assertThat(error.path("rejectedRows").asString()).isEqualTo("s3://out/rejected/p1/daily.rejected.csv");
    }

    @Test
    void objectsOutsideIncomingAreIgnored() {
        IncomingFile file = upload("archive/old.csv", "x".getBytes(StandardCharsets.UTF_8));

        processor.process(file);

        assertThat(jobStore.find(file.id())).isEmpty();
        assertThat(events.published()).isEmpty();
    }

    // ------------------------------------------------------------------ idempotency (FR8)

    @Test
    void duplicateDeliveryIsNotProcessedAgain() {
        IncomingFile file = upload(golden("mixed/input.csv"));
        processor.process(file);
        clock.advance(Duration.ofMinutes(1));

        processor.process(file); // SQS delivered the same event again

        assertThat(events.published()).hasSize(1);
        assertThat(job(file).attempt()).isEqualTo(1);
        assertMixedFileFullyProcessed(file);
    }

    @Test
    void identicalReUploadIsSkippedAndRemovedFromIncoming() {
        IncomingFile first = upload(golden("mixed/input.csv"));
        processor.process(first);

        IncomingFile again = upload(golden("mixed/input.csv")); // same bytes -> same ETag -> same job
        assertThat(again.id()).isEqualTo(first.id());
        processor.process(again);

        assertThat(events.published()).hasSize(1);
        assertThat(exists(IN, KEY)).isFalse();
    }

    @Test
    void correctedFileUnderTheSameNameIsANewJob() {
        IncomingFile v1 = upload(golden("mixed/input.csv"));
        processor.process(v1);

        IncomingFile v2 = upload(golden("reordered-header/input.csv"));
        processor.process(v2);

        assertThat(events.published()).extracting(e -> e.id().etag()).containsExactly(v1.id().etag(), v2.id().etag());
        assertThat(object(OUT, "processed/p1/daily.psv")).isEqualTo(golden("reordered-header/expected.psv"));
        assertThat(s3.keys(IN)).as("both versions keep their own audit copy").containsExactlyInAnyOrder(
                "archive/" + auditPrefix(v1) + "p1/daily.csv", "archive/" + auditPrefix(v2) + "p1/daily.csv");
    }

    // ------------------------------------------------------------------ the source changes under us

    @Test
    void eventForAnOverwrittenFileIsSuperseded() {
        IncomingFile v1 = upload(golden("mixed/input.csv"));
        IncomingFile v2 = upload(golden("reordered-header/input.csv")); // before v1's event is processed

        processor.process(v1);

        assertThat(job(v1).status()).isEqualTo(JobStatus.SUPERSEDED);
        assertThat(s3.keys(OUT)).isEmpty();
        assertThat(object(IN, KEY)).as("v2 untouched").isEqualTo(golden("reordered-header/input.csv"));
        assertThat(events.published()).singleElement().extracting(JobRecord::status).isEqualTo(JobStatus.SUPERSEDED);

        processor.process(v2);
        assertThat(job(v2).status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void overwriteDuringConversionAbortsTheStaleOutputs() {
        IncomingFile v1 = upload(golden("mixed/input.csv"));
        faults.onceBefore("ObjectStore.copyIfUnchanged", () -> upload(golden("reordered-header/input.csv")));

        processor.process(v1);

        assertThat(job(v1).status()).isEqualTo(JobStatus.SUPERSEDED);
        assertThat(s3.keys(OUT)).as("v1's outputs were never made visible").isEmpty();
        assertThat(s3.openUploads()).isZero();
        assertThat(object(IN, KEY)).isEqualTo(golden("reordered-header/input.csv"));
    }

    // ------------------------------------------------------------------ concurrency

    @Test
    void jobInProgressElsewhereIsRetriedLater() {
        IncomingFile file = upload(golden("mixed/input.csv"));
        jobStore.claim(file.id()); // another invocation is working on it

        assertThatThrownBy(() -> processor.process(file)).isInstanceOf(RetryLaterException.class);
        assertThat(s3.keys(OUT)).isEmpty();
        assertThat(exists(IN, KEY)).isTrue();
    }

    @Test
    void zombieAttemptStopsAfterATakeover() {
        IncomingFile file = upload(golden("mixed/input.csv"));
        // attempt 1 stalls before filing its outputs; its lease expires and a redelivery (attempt 2) runs fully
        faults.onceBefore("ObjectStore.copyIfUnchanged", () -> {
            clock.advance(LEASE);
            processor.process(file);
        });

        processor.process(file); // attempt 1 resumes: no exception, no second event, nothing overwritten

        assertMixedFileFullyProcessed(file);
        assertThat(job(file).attempt()).isEqualTo(2);
        assertThat(events.published()).hasSize(1);
        assertThat(s3.openUploads()).isZero();
    }

    // ------------------------------------------------------------------ crash at every step

    enum Failure { ERROR, KILL }

    static Stream<Arguments> everyStep() {
        List<Arguments> cases = new ArrayList<>();
        for (String step : List.of("JobStore.claim", "ObjectStore.openIfUnchanged", "ObjectStore.upload",
                "Upload.commit", "ObjectStore.copyIfUnchanged", "JobStore.complete", "ResultPublisher.publish",
                "JobStore.markNotified", "ObjectStore.deleteIfUnchanged", "JobMetrics.record")) {
            for (Failure failure : Failure.values()) {
                cases.add(Arguments.of(step, failure));
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{1} before {0}")
    @MethodSource("everyStep")
    void redeliveryAfterAFailureAtAnyStepEndsInTheSameState(String step, Failure failure) {
        IncomingFile file = upload(golden("mixed/input.csv"));
        if (failure == Failure.ERROR) {
            faults.crashBefore(step);
        } else {
            faults.killBefore(step);
        }

        int deliveries = 0;
        while (!(jobStore.find(file.id()).map(JobRecord::notified).orElse(false) && !exists(IN, KEY))) {
            assertThat(++deliveries).as("deliveries needed").isLessThanOrEqualTo(3);
            try {
                processor.process(file);
            } catch (Faults.Killed killed) {
                clock.advance(SQS_VISIBILITY_TIMEOUT); // the message reappears after the visibility timeout
            } catch (RuntimeException error) {
                clock.advance(SQS_VISIBILITY_TIMEOUT);
            }
        }

        // A metrics error is swallowed (best effort): the file is finished, so SQS has nothing to retry.
        boolean swallowed = step.equals("JobMetrics.record") && failure == Failure.ERROR;
        assertThat(deliveries).isEqualTo(swallowed ? 1 : 2);
        assertMixedFileFullyProcessed(file);
        // the only duplicate the design allows: killed between publishing and recording it (at least once)
        int expectedEvents = step.equals("JobStore.markNotified") ? 2 : 1;
        assertThat(events.published()).hasSize(expectedEvents)
                .allSatisfy(e -> assertThat(e.status()).isEqualTo(JobStatus.PARTIALLY_SUCCEEDED));
        if (failure == Failure.ERROR) {
            assertThat(s3.openUploads()).as("failed uploads are aborted, not left behind").isZero();
        }
        // Metrics: at most once per file (a kill right before recording loses them; never counted twice)
        assertThat(metrics.recorded()).hasSizeLessThanOrEqualTo(1);
    }

    // ------------------------------------------------------------------ metrics (NFR4, ADR 0015)

    @Test
    void aFinishedFileRecordsItsOutcomeAndHowLongItTookOnce() {
        IncomingFile file = upload(golden("mixed/input.csv"));
        faults.onceBefore("JobStore.complete", () -> clock.advance(Duration.ofMillis(2500)));

        processor.process(file);
        processor.process(file); // duplicate delivery: not new work

        assertThat(metrics.recorded()).singleElement().satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(job(file).outcome().orElseThrow());
            assertThat(r.duration()).isEqualTo(Duration.ofMillis(2500));
        });
    }

    @Test
    void aMetricsFailureDoesNotFailTheFile() {
        IncomingFile file = upload(golden("mixed/input.csv"));
        faults.crashBefore("JobMetrics.record");

        processor.process(file); // no exception: SQS must not redeliver a finished file

        assertMixedFileFullyProcessed(file);
        assertThat(events.published()).hasSize(1);
    }

    @Test
    void anAttemptThatFailsRecordsNothingTheRetryRecordsOnce() {
        IncomingFile file = upload(golden("mixed/input.csv"));
        faults.crashBefore("Upload.commit");
        assertThatThrownBy(() -> processor.process(file)).isInstanceOf(IllegalStateException.class);
        assertThat(metrics.recorded()).isEmpty();

        processor.process(file);

        assertThat(metrics.recorded()).hasSize(1);
    }

    // ------------------------------------------------------------------ logging context (NFR4)

    /** Records what FileJobProcessor logs, including each line's MDC (the JSON fields in production). */
    private ListAppender<ILoggingEvent> captureLogs() {
        Logger logger = (Logger) LoggerFactory.getLogger(FileJobProcessor.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    @Test
    void everyLineAboutAFileCarriesItsJobIdObjectKeyAndAttempt() {
        IncomingFile file = upload(golden("mixed/input.csv"));
        ListAppender<ILoggingEvent> logs = captureLogs();
        try {
            processor.process(file);
        } finally {
            ((Logger) LoggerFactory.getLogger(FileJobProcessor.class)).detachAppender(logs);
        }

        ILoggingEvent converted = logs.list.stream()
                .filter(e -> e.getFormattedMessage().startsWith("Converted ")).findFirst().orElseThrow();
        assertThat(converted.getMDCPropertyMap())
                .containsEntry("jobId", file.id().value())
                .containsEntry("objectKey", KEY)
                .containsEntry("attempt", "1");
        assertThat(MDC.getCopyOfContextMap()).as("context removed after the file").isNullOrEmpty();
    }

    @Test
    void theLoggingContextIsRemovedEvenWhenTheFileFails() {
        IncomingFile file = upload(golden("mixed/input.csv"));
        faults.crashBefore("Upload.commit");

        assertThatThrownBy(() -> processor.process(file)).isInstanceOf(RuntimeException.class);

        // Otherwise the next file on this warm Lambda would be logged under this file's jobId.
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }
}
