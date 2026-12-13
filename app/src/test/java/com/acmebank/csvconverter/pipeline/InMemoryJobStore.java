package com.acmebank.csvconverter.pipeline;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * In-memory {@link JobStore} for fast lifecycle tests. It passes the same {@link JobStoreContract} as the
 * DynamoDB adapter, so tests built on it test real behaviour, not our assumptions about it.
 * {@code synchronized} plays the role of DynamoDB's per-item atomic conditional writes.
 */
public final class InMemoryJobStore implements JobStore {

    private final Map<JobId, JobRecord> records = new HashMap<>();
    private final Duration lease;
    private final Clock clock;

    public InMemoryJobStore(Duration lease, Clock clock) {
        this.lease = lease;
        this.clock = clock;
    }

    @Override
    public synchronized ClaimResult claim(JobId id) {
        Instant now = now();
        JobRecord current = records.get(id);
        if (current == null) {
            records.put(id, new JobRecord(id, JobStatus.IN_PROGRESS, 1, now, Optional.of(now.plus(lease)),
                    Optional.empty(), Optional.empty(), false));
            return new ClaimResult.Claimed(1);
        }
        if (current.status().isFinal()) {
            return new ClaimResult.AlreadyFinal(current);
        }
        Instant leaseUntil = current.leaseUntil().orElse(Instant.EPOCH);
        if (leaseUntil.isAfter(now)) {
            return new ClaimResult.InProgressElsewhere(leaseUntil);
        }
        int attempt = current.attempt() + 1;
        records.put(id, new JobRecord(id, JobStatus.IN_PROGRESS, attempt, now, Optional.of(now.plus(lease)),
                Optional.empty(), Optional.empty(), current.notified()));
        return new ClaimResult.Claimed(attempt);
    }

    @Override
    public synchronized void complete(JobId id, int attempt, JobOutcome outcome) {
        JobRecord current = owned(id, attempt).orElseThrow(() -> new ClaimLostException(id, attempt));
        records.put(id, new JobRecord(id, outcome.status(), attempt, current.startedAt(), Optional.empty(),
                Optional.of(now()), Optional.of(outcome), current.notified()));
    }

    @Override
    public synchronized void release(JobId id, int attempt) {
        owned(id, attempt).ifPresent(current -> records.put(id, new JobRecord(id, current.status(), attempt,
                current.startedAt(), Optional.of(now()), Optional.empty(), Optional.empty(), current.notified())));
    }

    @Override
    public synchronized void markNotified(JobId id) {
        JobRecord r = records.get(id);
        if (r == null) {
            throw new IllegalStateException("Job " + id + " does not exist");
        }
        records.put(id, new JobRecord(id, r.status(), r.attempt(), r.startedAt(), r.leaseUntil(), r.finishedAt(),
                r.outcome(), true));
    }

    @Override
    public synchronized Optional<JobRecord> find(JobId id) {
        return Optional.ofNullable(records.get(id));
    }

    /** Simulates the operator's manual reprocessing step (runbook): delete the job record. */
    public synchronized void delete(JobId id) {
        records.remove(id);
    }

    private Optional<JobRecord> owned(JobId id, int attempt) {
        return Optional.ofNullable(records.get(id))
                .filter(r -> r.status() == JobStatus.IN_PROGRESS && r.attempt() == attempt);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
