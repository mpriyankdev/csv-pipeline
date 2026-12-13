package com.acmebank.csvconverter;

import com.acmebank.csvconverter.s3.S3EventParser;
import com.acmebank.csvconverter.pipeline.IncomingFile;
import com.acmebank.csvconverter.pipeline.RetryLaterException;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static com.acmebank.csvconverter.TestEvents.S3_TEST_EVENT;
import static com.acmebank.csvconverter.TestEvents.message;
import static com.acmebank.csvconverter.TestEvents.s3Event;
import static com.acmebank.csvconverter.TestEvents.sqsEvent;
import static org.assertj.core.api.Assertions.assertThat;

class ProcessFileEventsTest {

    private final S3EventParser parser = new S3EventParser(JsonMapper.builder().build());
    private final List<IncomingFile> processed = new ArrayList<>();

    @Test
    void processesEachCreatedObjectAndReportsNoFailures() {
        var function = new ProcessFileEvents(parser, processed::add);

        var response = function.apply(sqsEvent(
                message("m1", s3Event("ObjectCreated:Put", "in", "incoming/a.csv")),
                message("m2", s3Event("ObjectCreated:Put", "in", "incoming/b.csv"))));

        assertThat(processed).extracting(f -> f.id().key()).containsExactly("incoming/a.csv", "incoming/b.csv");
        assertThat(response.getBatchItemFailures()).isEmpty();
    }

    @Test
    void s3TestEventIsNotAFailure() {
        var function = new ProcessFileEvents(parser, processed::add);

        var response = function.apply(sqsEvent(message("t1", S3_TEST_EVENT)));

        assertThat(processed).isEmpty();
        assertThat(response.getBatchItemFailures()).isEmpty();
    }

    @Test
    void jobInProgressElsewhereIsRetriedLater() {
        var function = new ProcessFileEvents(parser, file -> {
            throw new RetryLaterException(file.id(), Instant.parse("2026-12-13T10:01:30Z"));
        });

        var response = function.apply(sqsEvent(message("busy", s3Event("ObjectCreated:Put", "in", "incoming/a.csv"))));

        assertThat(response.getBatchItemFailures())
                .extracting(SQSBatchResponse.BatchItemFailure::getItemIdentifier).containsExactly("busy");
    }

    @Test
    void reportsOnlyTheFailedMessage() {
        var function = new ProcessFileEvents(parser, ref -> {
            if (ref.id().key().contains("bad")) {
                throw new IllegalStateException("S3 unavailable");
            }
            processed.add(ref);
        });

        var response = function.apply(sqsEvent(
                message("ok", s3Event("ObjectCreated:Put", "in", "incoming/good.csv")),
                message("broken", s3Event("ObjectCreated:Put", "in", "incoming/bad.csv")),
                message("garbage", "not json")));

        assertThat(processed).extracting(f -> f.id().key()).containsExactly("incoming/good.csv");
        assertThat(response.getBatchItemFailures())
                .extracting(SQSBatchResponse.BatchItemFailure::getItemIdentifier)
                .containsExactly("broken", "garbage");
    }
}
