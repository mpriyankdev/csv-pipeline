package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.JobOutcome;
import com.acmebank.csvconverter.pipeline.JobRecord;
import com.acmebank.csvconverter.pipeline.ResultPublisher;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.TreeMap;

/**
 * Publishes the result event (FR6) to the {@code file-processing-results} topic. The JSON is built field by
 * field on purpose: this is a contract with other teams, so its shape must not change because a Java record
 * gained a field. {@code schemaVersion} lets it evolve; the {@code status} message attribute lets
 * subscribers filter without parsing the body (ADR 0005).
 *
 * <pre>
 * {"schemaVersion":1,"jobId":"in/incoming/a.csv#etag","bucket":"in","key":"incoming/a.csv","etag":"etag",
 *  "status":"PARTIALLY_SUCCEEDED","rowsRead":8,"rowsValid":3,"rowsRejected":5,
 *  "failureReason":"...",                       (only when present)
 *  "outputs":{"archived":"s3://...","ledger":"s3://...","rejected":"s3://..."},
 *  "attempt":1,"startedAt":"2026-12-13T10:00:00Z","finishedAt":"2026-12-13T10:00:07Z"}
 * </pre>
 */
public final class SnsResultPublisher implements ResultPublisher {

    public static final int SCHEMA_VERSION = 1;
    public static final String STATUS_ATTRIBUTE = "status";

    private final SnsClient sns;
    private final String topicArn;
    private final JsonMapper json;

    public SnsResultPublisher(SnsClient sns, String topicArn, JsonMapper json) {
        this.sns = sns;
        this.topicArn = topicArn;
        this.json = json;
    }

    @Override
    public void publish(JobRecord job) {
        JobOutcome outcome = job.outcome()
                .orElseThrow(() -> new IllegalArgumentException("Job " + job.id() + " has no outcome yet"));
        sns.publish(b -> b.topicArn(topicArn)
                .subject("file-processing-result")
                .message(toJson(job, outcome))
                .messageAttributes(Map.of(STATUS_ATTRIBUTE, MessageAttributeValue.builder()
                        .dataType("String").stringValue(outcome.status().name()).build())));
    }

    String toJson(JobRecord job, JobOutcome outcome) {
        ObjectNode event = json.createObjectNode();
        event.put("schemaVersion", SCHEMA_VERSION);
        event.put("jobId", job.id().value());
        event.put("bucket", job.id().bucket());
        event.put("key", job.id().key());
        event.put("etag", job.id().etag());
        event.put("status", outcome.status().name());
        event.put("rowsRead", outcome.rowsRead());
        event.put("rowsValid", outcome.rowsValid());
        event.put("rowsRejected", outcome.rowsRejected());
        outcome.failureReason().ifPresent(reason -> event.put("failureReason", reason));
        ObjectNode outputs = event.putObject("outputs");
        new TreeMap<>(outcome.outputs()).forEach(outputs::put); // sorted: stable, diff-friendly output
        event.put("attempt", job.attempt());
        event.put("startedAt", job.startedAt().toString());
        job.finishedAt().ifPresent(t -> event.put("finishedAt", t.toString()));
        return json.writeValueAsString(event);
    }
}
