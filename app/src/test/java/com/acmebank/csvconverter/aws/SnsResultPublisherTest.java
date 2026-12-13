package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.JobId;
import com.acmebank.csvconverter.pipeline.JobOutcome;
import com.acmebank.csvconverter.pipeline.JobRecord;
import com.acmebank.csvconverter.pipeline.JobStatus;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Pins the event JSON: it is a contract with downstream consumers, so any change must be deliberate. */
class SnsResultPublisherTest {

    private static final JobId ID = new JobId("in", "incoming/a.csv", "abc");
    private static final Instant STARTED = Instant.parse("2026-12-13T10:00:00Z");
    private static final Instant FINISHED = Instant.parse("2026-12-13T10:00:07Z");

    private final SnsResultPublisher publisher = new SnsResultPublisher(null, "arn:topic", JsonMapper.builder().build());

    private static JobRecord finished(JobOutcome outcome) {
        return new JobRecord(ID, outcome.status(), 2, STARTED, Optional.empty(), Optional.of(FINISHED),
                Optional.of(outcome), false);
    }

    @Test
    void partiallySucceededEvent() {
        var outcome = new JobOutcome(JobStatus.PARTIALLY_SUCCEEDED, 8, 3, 5, Optional.empty(), Map.of(
                "rejected", "s3://out/rejected/a.rejected.csv",
                "ledger", "s3://out/processed/a.psv",
                "archived", "s3://in/archive/a.csv"));

        assertThat(publisher.toJson(finished(outcome), outcome)).isEqualTo("""
                {"schemaVersion":1,"jobId":"in/incoming/a.csv#abc","bucket":"in","key":"incoming/a.csv",\
                "etag":"abc","status":"PARTIALLY_SUCCEEDED","rowsRead":8,"rowsValid":3,"rowsRejected":5,\
                "outputs":{"archived":"s3://in/archive/a.csv","ledger":"s3://out/processed/a.psv",\
                "rejected":"s3://out/rejected/a.rejected.csv"},\
                "attempt":2,"startedAt":"2026-12-13T10:00:00Z","finishedAt":"2026-12-13T10:00:07Z"}""");
    }

    @Test
    void failedEventCarriesTheReasonEscaped() {
        var outcome = new JobOutcome(JobStatus.FAILED, 0, 0, 0,
                Optional.of("invalid header: missing columns \"amount\""),
                Map.of("failed", "s3://in/failed/a.csv", "error", "s3://in/failed/a.error.json"));

        String json = publisher.toJson(finished(outcome), outcome);

        assertThat(json).contains("\"status\":\"FAILED\"",
                "\"failureReason\":\"invalid header: missing columns \\\"amount\\\"\"",
                "\"outputs\":{\"error\":\"s3://in/failed/a.error.json\",\"failed\":\"s3://in/failed/a.csv\"}");
    }

    @Test
    void refusesAJobWithoutOutcome() {
        var inProgress = new JobRecord(ID, JobStatus.IN_PROGRESS, 1, STARTED, Optional.of(FINISHED),
                Optional.empty(), Optional.empty(), false);

        assertThatThrownBy(() -> publisher.publish(inProgress)).isInstanceOf(IllegalArgumentException.class);
    }
}
