package com.acmebank.csvconverter.s3;

import com.acmebank.csvconverter.pipeline.IncomingFile;
import com.acmebank.csvconverter.pipeline.JobId;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns the body of an SQS message (an S3 event notification as JSON) into the objects it refers to.
 *
 * <ul>
 *   <li>{@code s3:TestEvent} (sent once when the notification is configured) yields no objects.</li>
 *   <li>Only {@code ObjectCreated:*} records are returned.</li>
 *   <li>Keys arrive URL-encoded ({@code my+file%282%29.csv}); they are decoded here.</li>
 *   <li>The object's {@code eTag} and the record's {@code eventTime} are required: they identify the job.</li>
 * </ul>
 * Anything that is not a readable S3 notification throws {@link UnreadableMessageException}: retrying cannot
 * help, so the handler sends the message straight to the DLQ, where someone can look at it (ADR 0016).
 */
@Component
public class S3EventParser {

    private final JsonMapper json;

    public S3EventParser(JsonMapper json) {
        this.json = json;
    }

    public List<IncomingFile> parse(String messageBody) {
        JsonNode root;
        try {
            root = json.readTree(messageBody);
        } catch (JacksonException e) {
            throw new UnreadableMessageException("Message body is not JSON: " + e.getOriginalMessage(), e);
        }

        if ("s3:TestEvent".equals(root.path("Event").asString(""))) {
            return List.of();
        }

        JsonNode records = root.path("Records");
        if (!records.isArray()) {
            throw new UnreadableMessageException("Not an S3 event notification: no 'Records' array");
        }

        List<IncomingFile> files = new ArrayList<>();
        for (JsonNode record : records) {
            if (!record.path("eventName").asString("").startsWith("ObjectCreated:")) {
                continue;
            }
            String bucket = record.path("s3").path("bucket").path("name").asString("");
            String encodedKey = record.path("s3").path("object").path("key").asString("");
            String etag = record.path("s3").path("object").path("eTag").asString("");
            String eventTime = record.path("eventTime").asString("");
            if (bucket.isBlank() || encodedKey.isBlank()) {
                throw new UnreadableMessageException("S3 event record without bucket name or object key");
            }
            if (etag.isBlank() || eventTime.isBlank()) {
                // S3 always sends both for ObjectCreated: without them we cannot identify the job (FR8)
                throw new UnreadableMessageException("S3 event record without eTag or eventTime");
            }
            files.add(new IncomingFile(new JobId(bucket, decodeKey(encodedKey), etag), parseTime(eventTime)));
        }
        return files;
    }

    private static String decodeKey(String encodedKey) {
        try {
            return URLDecoder.decode(encodedKey, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new UnreadableMessageException("S3 event record with a malformed key encoding: " + encodedKey, e);
        }
    }

    private static Instant parseTime(String eventTime) {
        try {
            return Instant.parse(eventTime);
        } catch (DateTimeParseException e) {
            throw new UnreadableMessageException("S3 event record with an invalid eventTime: " + eventTime, e);
        }
    }
}
