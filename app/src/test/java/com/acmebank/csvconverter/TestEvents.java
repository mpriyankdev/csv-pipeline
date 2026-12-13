package com.acmebank.csvconverter;

import com.amazonaws.services.lambda.runtime.events.SQSEvent;

import java.util.List;

/** Shared fixtures: S3 notifications and SQS events as Lambda receives them. */
public final class TestEvents {

    public static final String S3_TEST_EVENT = """
            {"Service":"Amazon S3","Event":"s3:TestEvent","Time":"2026-12-13T10:00:00Z",
             "Bucket":"local-acme-txn-inbound","RequestId":"1","HostId":"2"}
            """;

    public static final String EVENT_TIME = "2026-12-13T10:00:00.123Z";

    private TestEvents() {
    }

    public static String s3Event(String eventName, String bucket, String key) {
        return s3Event(eventName, bucket, key, "abc");
    }

    /** @param key URL-encoded, as S3 sends it */
    public static String s3Event(String eventName, String bucket, String key, String etag) {
        return """
                {"Records":[{"eventVersion":"2.1","eventSource":"aws:s3","awsRegion":"us-east-1",
                  "eventTime":"%s","eventName":"%s",
                  "s3":{"bucket":{"name":"%s"},"object":{"key":"%s","size":42,"eTag":"%s"}}}]}
                """.formatted(EVENT_TIME, eventName, bucket, key, etag);
    }

    public static SQSEvent sqsEvent(SQSEvent.SQSMessage... messages) {
        var event = new SQSEvent();
        event.setRecords(List.of(messages));
        return event;
    }

    public static SQSEvent.SQSMessage message(String id, String body) {
        var m = new SQSEvent.SQSMessage();
        m.setMessageId(id);
        m.setBody(body);
        return m;
    }
}
