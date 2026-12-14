package com.acmebank.csvconverter;

import com.acmebank.csvconverter.s3.S3EventParser;
import com.acmebank.csvconverter.pipeline.DeadLetters;
import com.acmebank.csvconverter.pipeline.InMemoryDeadLetters;
import com.acmebank.csvconverter.pipeline.IncomingFile;
import com.acmebank.csvconverter.pipeline.RetryLaterException;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static com.acmebank.csvconverter.TestEvents.S3_TEST_EVENT;
import static com.acmebank.csvconverter.TestEvents.message;
import static com.acmebank.csvconverter.TestEvents.s3Event;
import static com.acmebank.csvconverter.TestEvents.sqsEvent;
import static org.assertj.core.api.Assertions.assertThat;

class ProcessFileEventsTest {

    private final S3EventParser parser = new S3EventParser(JsonMapper.builder().build());
    private final List<IncomingFile> processed = new ArrayList<>();
    private final InMemoryDeadLetters deadLetters = new InMemoryDeadLetters();

    @Test
    void processesEachCreatedObjectAndReportsNoFailures() {
        var function = new ProcessFileEvents(parser, deadLetters, processed::add);

        var response = function.apply(sqsEvent(
                message("m1", s3Event("ObjectCreated:Put", "in", "incoming/a.csv")),
                message("m2", s3Event("ObjectCreated:Put", "in", "incoming/b.csv"))));

        assertThat(processed).extracting(f -> f.id().key()).containsExactly("incoming/a.csv", "incoming/b.csv");
        assertThat(response.getBatchItemFailures()).isEmpty();
    }

    @Test
    void s3TestEventIsNotAFailure() {
        var function = new ProcessFileEvents(parser, deadLetters, processed::add);

        var response = function.apply(sqsEvent(message("t1", S3_TEST_EVENT)));

        assertThat(processed).isEmpty();
        assertThat(response.getBatchItemFailures()).isEmpty();
    }

    @Test
    void jobInProgressElsewhereIsRetriedLater() {
        var function = new ProcessFileEvents(parser, deadLetters, file -> {
            throw new RetryLaterException(file.id(), Instant.parse("2026-12-13T10:01:30Z"));
        });

        var response = function.apply(sqsEvent(message("busy", s3Event("ObjectCreated:Put", "in", "incoming/a.csv"))));

        assertThat(response.getBatchItemFailures())
                .extracting(SQSBatchResponse.BatchItemFailure::getItemIdentifier).containsExactly("busy");
    }

    @Test
    void reportsOnlyTheFailedMessage() {
        var function = new ProcessFileEvents(parser, deadLetters, ref -> {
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
        // "broken" may succeed next time (S3 back): retried. "garbage" never can: dead-lettered at once.
        assertThat(response.getBatchItemFailures())
                .extracting(SQSBatchResponse.BatchItemFailure::getItemIdentifier)
                .containsExactly("broken");
        assertThat(deadLetters.sent()).extracting(InMemoryDeadLetters.Sent::originalMessageId).containsExactly("garbage");
    }

    static Stream<Arguments> unreadableMessages() {
        String created = s3Event("ObjectCreated:Put", "in", "incoming/a.csv");
        return Stream.of(
                Arguments.of("not JSON", "not json"),
                Arguments.of("no Records", "{\"hello\":\"world\"}"),
                Arguments.of("no eTag", created.replace("\"eTag\":\"abc\"", "\"size\":1")),
                Arguments.of("bad eventTime", created.replace(TestEvents.EVENT_TIME, "yesterday")),
                Arguments.of("bad key encoding", s3Event("ObjectCreated:Put", "in", "incoming/%zz.csv")),
                Arguments.of("no bucket", s3Event("ObjectCreated:Put", "", "incoming/a.csv")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unreadableMessages")
    void anUnreadableMessageGoesStraightToTheDeadLetterQueue(String why, String body) {
        var function = new ProcessFileEvents(parser, deadLetters, processed::add);

        var response = function.apply(sqsEvent(message("poison-1", body)));

        assertThat(response.getBatchItemFailures()).as("not retried: SQS deletes it").isEmpty();
        assertThat(processed).isEmpty();
        assertThat(deadLetters.sent()).singleElement().satisfies(sent -> {
            assertThat(sent.body()).isEqualTo(body);
            assertThat(sent.originalMessageId()).isEqualTo("poison-1");
            assertThat(sent.reason()).isNotBlank();
        });
    }

    @Test
    void ifTheDeadLetterQueueCannotBeReachedTheMessageIsRetried() {
        DeadLetters unreachable = (body, id, reason) -> {
            throw new IllegalStateException("SQS unavailable");
        };
        var function = new ProcessFileEvents(parser, unreachable, processed::add);

        var response = function.apply(sqsEvent(message("poison-1", "not json")));

        // Never lost: the normal path (3 deliveries, then SQS moves it to the DLQ itself)
        assertThat(response.getBatchItemFailures())
                .extracting(SQSBatchResponse.BatchItemFailure::getItemIdentifier).containsExactly("poison-1");
    }

    @Test
    void aFailureWhileProcessingIsRetriedNeverDeadLettered() {
        var function = new ProcessFileEvents(parser, deadLetters, file -> {
            throw new IllegalArgumentException("a bug, or something that may pass next time");
        });

        var response = function.apply(sqsEvent(message("m1", s3Event("ObjectCreated:Put", "in", "incoming/a.csv"))));

        assertThat(response.getBatchItemFailures()).hasSize(1);
        assertThat(deadLetters.sent()).isEmpty();
    }
}
