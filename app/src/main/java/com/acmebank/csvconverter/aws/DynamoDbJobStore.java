package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.ClaimLostException;
import com.acmebank.csvconverter.pipeline.ClaimResult;
import com.acmebank.csvconverter.pipeline.JobId;
import com.acmebank.csvconverter.pipeline.JobOutcome;
import com.acmebank.csvconverter.pipeline.JobRecord;
import com.acmebank.csvconverter.pipeline.JobStatus;
import com.acmebank.csvconverter.pipeline.JobStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * {@link JobStore} on the DynamoDB {@code file-jobs} table (ADR 0005, 0010). Every state change is ONE
 * conditional write, so DynamoDB itself decides which of two racing invocations wins; there is no
 * read-then-write window.
 *
 * <p>Item layout (partition key {@code jobId}): bucket, objectKey, etag, status, attempt, startedAt and
 * finishedAt (ISO-8601, for humans), leaseUntil (epoch millis, a number so conditions can compare it),
 * rowsRead/rowsValid/rowsRejected, failureReason, outputs (map), notified.
 */
public final class DynamoDbJobStore implements JobStore {

    private static final Logger log = LoggerFactory.getLogger(DynamoDbJobStore.class);

    /** Lost races before giving up; the message is then retried by SQS. Only reachable under heavy contention. */
    private static final int MAX_CLAIM_ROUNDS = 5;

    static final String JOB_ID = "jobId";
    static final String BUCKET = "bucket";
    static final String OBJECT_KEY = "objectKey";
    static final String ETAG = "etag";
    static final String STATUS = "status";
    static final String ATTEMPT = "attempt";
    static final String STARTED_AT = "startedAt";
    static final String LEASE_UNTIL = "leaseUntil";
    static final String FINISHED_AT = "finishedAt";
    static final String ROWS_READ = "rowsRead";
    static final String ROWS_VALID = "rowsValid";
    static final String ROWS_REJECTED = "rowsRejected";
    static final String FAILURE_REASON = "failureReason";
    static final String OUTPUTS = "outputs";
    static final String NOTIFIED = "notified";

    private final DynamoDbClient dynamo;
    private final String table;
    private final Duration lease;
    private final Clock clock;

    /**
     * @param lease how long a claim is exclusive; must exceed the Lambda timeout, or a slow but healthy
     *              attempt could be taken over while still running (fencing would then reject its result)
     */
    public DynamoDbJobStore(DynamoDbClient dynamo, String table, Duration lease, Clock clock) {
        this.dynamo = dynamo;
        this.table = table;
        this.lease = lease;
        this.clock = clock;
    }

    @Override
    public ClaimResult claim(JobId id) {
        for (int round = 0; round < MAX_CLAIM_ROUNDS; round++) {
            Instant now = now();
            if (create(id, now)) {
                return new ClaimResult.Claimed(1);
            }
            Optional<JobRecord> existing = find(id);
            if (existing.isEmpty()) {
                continue; // deleted in between (manual reprocessing): try to create it again
            }
            JobRecord current = existing.get();
            if (current.status().isFinal()) {
                return new ClaimResult.AlreadyFinal(current);
            }
            Instant leaseUntil = current.leaseUntil().orElse(Instant.EPOCH);
            if (leaseUntil.isAfter(now)) {
                return new ClaimResult.InProgressElsewhere(leaseUntil);
            }
            if (takeOver(id, current.attempt(), now)) {
                log.warn("Job {}: lease of attempt {} expired at {}, taken over as attempt {}",
                        id, current.attempt(), leaseUntil, current.attempt() + 1);
                return new ClaimResult.Claimed(current.attempt() + 1);
            }
            // someone else changed the item between our read and our write: look again
        }
        throw new IllegalStateException("Could not claim " + id + " after " + MAX_CLAIM_ROUNDS + " contended rounds");
    }

    private boolean create(JobId id, Instant now) {
        Map<String, AttributeValue> item = new HashMap<>(key(id));
        item.put(BUCKET, s(id.bucket()));
        item.put(OBJECT_KEY, s(id.key()));
        item.put(ETAG, s(id.etag()));
        item.put(STATUS, s(JobStatus.IN_PROGRESS.name()));
        item.put(ATTEMPT, n(1));
        item.put(STARTED_AT, s(now.toString()));
        item.put(LEASE_UNTIL, n(now.plus(lease).toEpochMilli()));
        item.put(NOTIFIED, AttributeValue.fromBool(false));
        try {
            dynamo.putItem(b -> b.tableName(table).item(item)
                    .conditionExpression("attribute_not_exists(#id)")
                    .expressionAttributeNames(Map.of("#id", JOB_ID)));
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    private boolean takeOver(JobId id, int seenAttempt, Instant now) {
        try {
            dynamo.updateItem(b -> b.tableName(table).key(key(id))
                    .updateExpression("SET #attempt = :next, #startedAt = :now, #leaseUntil = :lease")
                    .conditionExpression("#status = :inProgress AND #attempt = :seen AND #leaseUntil <= :nowMillis")
                    .expressionAttributeNames(Map.of("#attempt", ATTEMPT, "#startedAt", STARTED_AT,
                            "#leaseUntil", LEASE_UNTIL, "#status", STATUS))
                    .expressionAttributeValues(Map.of(
                            ":next", n(seenAttempt + 1L),
                            ":now", s(now.toString()),
                            ":lease", n(now.plus(lease).toEpochMilli()),
                            ":inProgress", s(JobStatus.IN_PROGRESS.name()),
                            ":seen", n(seenAttempt),
                            ":nowMillis", n(now.toEpochMilli()))));
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    @Override
    public void complete(JobId id, int attempt, JobOutcome outcome) {
        var names = new HashMap<String, String>();
        var values = new HashMap<String, AttributeValue>();
        var set = new StringBuilder("SET #status = :status, #finishedAt = :finishedAt, "
                + "#rowsRead = :rowsRead, #rowsValid = :rowsValid, #rowsRejected = :rowsRejected");
        names.putAll(Map.of("#status", STATUS, "#finishedAt", FINISHED_AT, "#rowsRead", ROWS_READ,
                "#rowsValid", ROWS_VALID, "#rowsRejected", ROWS_REJECTED, "#attempt", ATTEMPT,
                "#leaseUntil", LEASE_UNTIL));
        values.putAll(Map.of(":status", s(outcome.status().name()), ":finishedAt", s(now().toString()),
                ":rowsRead", n(outcome.rowsRead()), ":rowsValid", n(outcome.rowsValid()),
                ":rowsRejected", n(outcome.rowsRejected()),
                ":inProgress", s(JobStatus.IN_PROGRESS.name()), ":attempt", n(attempt)));
        outcome.failureReason().ifPresent(reason -> {
            set.append(", #failureReason = :failureReason");
            names.put("#failureReason", FAILURE_REASON);
            values.put(":failureReason", s(reason));
        });
        if (!outcome.outputs().isEmpty()) {
            set.append(", #outputs = :outputs");
            names.put("#outputs", OUTPUTS);
            values.put(":outputs", AttributeValue.fromM(outcome.outputs().entrySet().stream()
                    .collect(Collectors.toMap(Map.Entry::getKey, e -> s(e.getValue())))));
        }
        try {
            dynamo.updateItem(b -> b.tableName(table).key(key(id))
                    .updateExpression(set + " REMOVE #leaseUntil")
                    .conditionExpression("#status = :inProgress AND #attempt = :attempt")
                    .expressionAttributeNames(names)
                    .expressionAttributeValues(values));
        } catch (ConditionalCheckFailedException e) {
            throw new ClaimLostException(id, attempt);
        }
    }

    @Override
    public void release(JobId id, int attempt) {
        try {
            dynamo.updateItem(b -> b.tableName(table).key(key(id))
                    .updateExpression("SET #leaseUntil = :now")
                    .conditionExpression("#status = :inProgress AND #attempt = :attempt")
                    .expressionAttributeNames(Map.of("#leaseUntil", LEASE_UNTIL, "#status", STATUS,
                            "#attempt", ATTEMPT))
                    .expressionAttributeValues(Map.of(":now", n(now().toEpochMilli()),
                            ":inProgress", s(JobStatus.IN_PROGRESS.name()), ":attempt", n(attempt))));
        } catch (ConditionalCheckFailedException e) {
            log.debug("Job {}: release by attempt {} ignored, no longer owned", id, attempt);
        }
    }

    @Override
    public void markNotified(JobId id) {
        try {
            dynamo.updateItem(b -> b.tableName(table).key(key(id))
                    .updateExpression("SET #notified = :true")
                    .conditionExpression("attribute_exists(#id)")
                    .expressionAttributeNames(Map.of("#notified", NOTIFIED, "#id", JOB_ID))
                    .expressionAttributeValues(Map.of(":true", AttributeValue.fromBool(true))));
        } catch (ConditionalCheckFailedException e) {
            throw new IllegalStateException("Job " + id + " does not exist", e);
        }
    }

    @Override
    public Optional<JobRecord> find(JobId id) {
        var response = dynamo.getItem(b -> b.tableName(table).key(key(id)).consistentRead(true));
        if (!response.hasItem() || response.item().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(toRecord(id, response.item()));
    }

    private static JobRecord toRecord(JobId id, Map<String, AttributeValue> item) {
        JobStatus status = JobStatus.valueOf(item.get(STATUS).s());
        Optional<JobOutcome> outcome = Optional.empty();
        if (status.isFinal()) {
            Map<String, String> outputs = Optional.ofNullable(item.get(OUTPUTS)).map(AttributeValue::m)
                    .orElse(Map.of()).entrySet().stream()
                    .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().s()));
            outcome = Optional.of(new JobOutcome(status, longOr0(item, ROWS_READ), longOr0(item, ROWS_VALID),
                    longOr0(item, ROWS_REJECTED), Optional.ofNullable(item.get(FAILURE_REASON)).map(AttributeValue::s),
                    outputs));
        }
        return new JobRecord(id, status, Integer.parseInt(item.get(ATTEMPT).n()),
                Instant.parse(item.get(STARTED_AT).s()),
                Optional.ofNullable(item.get(LEASE_UNTIL)).map(v -> Instant.ofEpochMilli(Long.parseLong(v.n()))),
                Optional.ofNullable(item.get(FINISHED_AT)).map(v -> Instant.parse(v.s())),
                outcome,
                Optional.ofNullable(item.get(NOTIFIED)).map(AttributeValue::bool).orElse(false));
    }

    private static long longOr0(Map<String, AttributeValue> item, String name) {
        AttributeValue v = item.get(name);
        return v == null ? 0 : Long.parseLong(v.n());
    }

    /** Millisecond precision: what DynamoDB stores is what a later read returns. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private static Map<String, AttributeValue> key(JobId id) {
        return Map.of(JOB_ID, s(id.value()));
    }

    private static AttributeValue s(String value) {
        return AttributeValue.fromS(value);
    }

    private static AttributeValue n(long value) {
        return AttributeValue.fromN(Long.toString(value));
    }
}
