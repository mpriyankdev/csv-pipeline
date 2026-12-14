package com.acmebank.csvconverter.s3;

import com.acmebank.csvconverter.pipeline.IncomingFile;
import com.acmebank.csvconverter.pipeline.JobId;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;

import static com.acmebank.csvconverter.TestEvents.EVENT_TIME;
import com.acmebank.csvconverter.TestEvents;

import static com.acmebank.csvconverter.TestEvents.S3_TEST_EVENT;
import static com.acmebank.csvconverter.TestEvents.s3Event;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class S3EventParserTest {

    private final S3EventParser parser = new S3EventParser(JsonMapper.builder().build());

    @Test
    void returnsCreatedObjectWithUrlDecodedKeyETagAndEventTime() {
        var body = s3Event("ObjectCreated:Put", "local-acme-txn-inbound",
                "incoming/p1/2026-12-13/daily+txns%282%29.csv");

        assertThat(parser.parse(body)).containsExactly(new IncomingFile(
                new JobId("local-acme-txn-inbound", "incoming/p1/2026-12-13/daily txns(2).csv", "abc"),
                Instant.parse(EVENT_TIME)));
    }

    @Test
    void ignoresS3TestEvent() {
        assertThat(parser.parse(S3_TEST_EVENT)).isEmpty();
    }

    @Test
    void ignoresNonCreateEvents() {
        assertThat(parser.parse(s3Event("ObjectRemoved:Delete", "b", "incoming/x.csv"))).isEmpty();
    }

    @Test
    void rejectsARecordWithoutETag() {
        var body = s3Event("ObjectCreated:Put", "b", "incoming/x.csv").replace("\"eTag\":\"abc\"", "\"size\":1");

        assertThatThrownBy(() -> parser.parse(body)).isInstanceOf(UnreadableMessageException.class)
                .hasMessageContaining("eTag");
    }

    @Test
    void rejectsMessagesThatAreNotS3Notifications() {
        assertThatThrownBy(() -> parser.parse("{\"hello\":\"world\"}"))
                .isInstanceOf(UnreadableMessageException.class)
                .hasMessageContaining("Records");
    }

    @Test
    void rejectsInvalidJson() {
        assertThatThrownBy(() -> parser.parse("not json")).isInstanceOf(UnreadableMessageException.class)
                .hasMessageContaining("not JSON");
    }

    @Test
    void rejectsAnInvalidEventTime() {
        var body = s3Event("ObjectCreated:Put", "b", "incoming/x.csv").replace(TestEvents.EVENT_TIME, "yesterday");

        assertThatThrownBy(() -> parser.parse(body)).isInstanceOf(UnreadableMessageException.class)
                .hasMessageContaining("eventTime");
    }

    @Test
    void rejectsABrokenKeyEncoding() {
        var body = s3Event("ObjectCreated:Put", "b", "incoming/%zz.csv");

        assertThatThrownBy(() -> parser.parse(body)).isInstanceOf(UnreadableMessageException.class)
                .hasMessageContaining("key");
    }
}
