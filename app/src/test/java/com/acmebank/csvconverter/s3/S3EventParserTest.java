package com.acmebank.csvconverter.s3;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static com.acmebank.csvconverter.TestEvents.S3_TEST_EVENT;
import static com.acmebank.csvconverter.TestEvents.s3Event;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class S3EventParserTest {

    private final S3EventParser parser = new S3EventParser(JsonMapper.builder().build());

    @Test
    void returnsCreatedObjectWithUrlDecodedKey() {
        var body = s3Event("ObjectCreated:Put", "local-acme-txn-inbound",
                "incoming/p1/2026-12-13/daily+txns%282%29.csv");

        assertThat(parser.parse(body)).containsExactly(
                new S3ObjectRef("local-acme-txn-inbound", "incoming/p1/2026-12-13/daily txns(2).csv"));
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
    void rejectsMessagesThatAreNotS3Notifications() {
        assertThatThrownBy(() -> parser.parse("{\"hello\":\"world\"}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Records");
    }

    @Test
    void rejectsInvalidJson() {
        assertThatThrownBy(() -> parser.parse("not json")).isInstanceOf(RuntimeException.class);
    }
}
