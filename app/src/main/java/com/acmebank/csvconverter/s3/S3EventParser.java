package com.acmebank.csvconverter.s3;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns the body of an SQS message (an S3 event notification as JSON) into the objects it refers to.
 *
 * <ul>
 *   <li>{@code s3:TestEvent} (sent once when the notification is configured) yields no objects.</li>
 *   <li>Only {@code ObjectCreated:*} records are returned.</li>
 *   <li>Keys arrive URL-encoded ({@code my+file%282%29.csv}); they are decoded here.</li>
 * </ul>
 * Anything that is not an S3 notification is an error: the message is then retried and ends in the DLQ,
 * where someone can look at it.
 */
@Component
public class S3EventParser {

    private final JsonMapper json;

    public S3EventParser(JsonMapper json) {
        this.json = json;
    }

    public List<S3ObjectRef> parse(String messageBody) {
        JsonNode root = json.readTree(messageBody);

        if ("s3:TestEvent".equals(root.path("Event").asString(""))) {
            return List.of();
        }

        JsonNode records = root.path("Records");
        if (!records.isArray()) {
            throw new IllegalArgumentException("Not an S3 event notification: no 'Records' array");
        }

        List<S3ObjectRef> refs = new ArrayList<>();
        for (JsonNode record : records) {
            if (!record.path("eventName").asString("").startsWith("ObjectCreated:")) {
                continue;
            }
            String bucket = record.path("s3").path("bucket").path("name").asString("");
            String encodedKey = record.path("s3").path("object").path("key").asString("");
            refs.add(new S3ObjectRef(bucket, URLDecoder.decode(encodedKey, StandardCharsets.UTF_8)));
        }
        return refs;
    }
}
