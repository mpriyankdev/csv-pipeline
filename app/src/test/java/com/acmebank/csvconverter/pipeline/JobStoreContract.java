package com.acmebank.csvconverter.pipeline;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The behaviour every {@link JobStore} must have (ADR 0010). Run against the in-memory fake (unit test) and
 * against DynamoDB on Floci (integration test): if both pass, lifecycle tests using the fake are trustworthy.
 */
public abstract class JobStoreContract {

    protected static final Duration LEASE = Duration.ofSeconds(90);
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");

    protected MutableClock clock;
    protected JobStore store;

    protected abstract JobStore createStore(Duration lease, Clock clock);

    @BeforeEach
    void setUpStore() {
        clock = new MutableClock(T0);
        store = createStore(LEASE, clock);
    }

    /** Unique per test, so implementations may share one table. */
    private static JobId newJob() {
        return new JobId("in", "incoming/" + UUID.randomUUID() + ".csv", "\"d41d8cd98f00b204e9800998ecf8427e\"");
    }

    private static JobOutcome partial() {
        return new JobOutcome(JobStatus.PARTIALLY_SUCCEEDED, 8, 3, 5, Optional.empty(),
                Map.of(JobOutcome.Outputs.LEDGER, "s3://out/processed/x.psv",
                        JobOutcome.Outputs.REJECTED, "s3://out/rejected/x.rejected.csv"));
    }

    @Test
    void firstClaimCreatesAnInProgressJob() {
        JobId id = newJob();

        assertThat(store.claim(id)).isEqualTo(new ClaimResult.Claimed(1));

        JobRecord r = store.find(id).orElseThrow();
        assertThat(r.id()).isEqualTo(id);
        assertThat(r.status()).isEqualTo(JobStatus.IN_PROGRESS);
        assertThat(r.attempt()).isEqualTo(1);
        assertThat(r.startedAt()).isEqualTo(T0);
        assertThat(r.leaseUntil()).contains(T0.plus(LEASE));
        assertThat(r.finishedAt()).isEmpty();
        assertThat(r.outcome()).isEmpty();
        assertThat(r.notified()).isFalse();
    }

    @Test
    void secondClaimWhileTheLeaseIsValidIsInProgressElsewhere() {
        JobId id = newJob();
        store.claim(id);
        clock.advance(LEASE.minusSeconds(1));

        assertThat(store.claim(id)).isEqualTo(new ClaimResult.InProgressElsewhere(T0.plus(LEASE)));
    }

    @Test
    void completeRecordsTheOutcomeAndEndsTheLease() {
        JobId id = newJob();
        store.claim(id);
        clock.advance(Duration.ofSeconds(7));

        store.complete(id, 1, partial());

        JobRecord r = store.find(id).orElseThrow();
        assertThat(r.status()).isEqualTo(JobStatus.PARTIALLY_SUCCEEDED);
        assertThat(r.outcome()).contains(partial());
        assertThat(r.startedAt()).isEqualTo(T0);
        assertThat(r.finishedAt()).contains(T0.plusSeconds(7));
        assertThat(r.leaseUntil()).isEmpty();
    }

    @Test
    void failureReasonRoundTrips() {
        JobId id = newJob();
        store.claim(id);
        var failed = new JobOutcome(JobStatus.FAILED, 0, 0, 0, Optional.of("invalid header: missing columns \"amount\""),
                Map.of(JobOutcome.Outputs.FAILED, "s3://in/failed/x.csv"));

        store.complete(id, 1, failed);

        assertThat(store.find(id).orElseThrow().outcome()).contains(failed);
    }

    @Test
    void outcomeWithoutOutputsRoundTrips() {
        JobId id = newJob();
        store.claim(id);
        var superseded = new JobOutcome(JobStatus.SUPERSEDED, 0, 0, 0, Optional.empty(), Map.of());

        store.complete(id, 1, superseded);

        assertThat(store.find(id).orElseThrow().outcome()).contains(superseded);
    }

    @Test
    void claimAfterCompletionIsAlreadyFinal() {
        JobId id = newJob();
        store.claim(id);
        store.complete(id, 1, partial());

        var result = store.claim(id);

        assertThat(result).isInstanceOf(ClaimResult.AlreadyFinal.class);
        assertThat(((ClaimResult.AlreadyFinal) result).record().outcome()).contains(partial());
    }

    @Test
    void sameKeyWithOtherContentIsAnotherJob() {
        JobId id = newJob();
        store.claim(id);
        store.complete(id, 1, partial());

        JobId corrected = new JobId(id.bucket(), id.key(), "0cc175b9c0f1b6a831c399e269772661");

        assertThat(store.claim(corrected)).isEqualTo(new ClaimResult.Claimed(1));
    }

    @Test
    void expiredLeaseIsTakenOverWithTheNextAttempt() {
        JobId id = newJob();
        store.claim(id);
        clock.advance(LEASE); // leaseUntil == now: expired

        assertThat(store.claim(id)).isEqualTo(new ClaimResult.Claimed(2));

        JobRecord r = store.find(id).orElseThrow();
        assertThat(r.attempt()).isEqualTo(2);
        assertThat(r.startedAt()).isEqualTo(T0.plus(LEASE));
        assertThat(r.leaseUntil()).contains(T0.plus(LEASE).plus(LEASE));
    }

    @Test
    void zombieAttemptCannotCompleteAfterATakeover() {
        JobId id = newJob();
        store.claim(id);
        clock.advance(LEASE.plusSeconds(1));
        store.claim(id); // attempt 2 takes over

        assertThatThrownBy(() -> store.complete(id, 1, partial())).isInstanceOf(ClaimLostException.class);

        assertThat(store.find(id).orElseThrow().status()).isEqualTo(JobStatus.IN_PROGRESS);
        store.complete(id, 2, partial());
        assertThat(store.find(id).orElseThrow().status()).isEqualTo(JobStatus.PARTIALLY_SUCCEEDED);
    }

    @Test
    void completingTwiceIsRejected() {
        JobId id = newJob();
        store.claim(id);
        store.complete(id, 1, partial());

        var failed = new JobOutcome(JobStatus.FAILED, 0, 0, 0, Optional.of("x"), Map.of());
        assertThatThrownBy(() -> store.complete(id, 1, failed)).isInstanceOf(ClaimLostException.class);
        assertThat(store.find(id).orElseThrow().outcome()).contains(partial());
    }

    @Test
    void completingAnUnknownJobIsRejected() {
        assertThatThrownBy(() -> store.complete(newJob(), 1, partial())).isInstanceOf(ClaimLostException.class);
    }

    @Test
    void releaseAllowsAnImmediateTakeover() {
        JobId id = newJob();
        store.claim(id);

        store.release(id, 1);

        assertThat(store.claim(id)).isEqualTo(new ClaimResult.Claimed(2));
    }

    @Test
    void releaseByAStaleAttemptIsIgnored() {
        JobId id = newJob();
        store.claim(id);
        clock.advance(LEASE);
        store.claim(id); // attempt 2

        store.release(id, 1);

        assertThat(store.claim(id)).isInstanceOf(ClaimResult.InProgressElsewhere.class);
    }

    @Test
    void releaseOfAFinalJobIsIgnored() {
        JobId id = newJob();
        store.claim(id);
        store.complete(id, 1, partial());

        store.release(id, 1);

        assertThat(store.find(id).orElseThrow().status()).isEqualTo(JobStatus.PARTIALLY_SUCCEEDED);
    }

    @Test
    void markNotifiedIsRecorded() {
        JobId id = newJob();
        store.claim(id);
        store.complete(id, 1, partial());

        store.markNotified(id);

        assertThat(store.find(id).orElseThrow().notified()).isTrue();
        assertThat(((ClaimResult.AlreadyFinal) store.claim(id)).record().notified()).isTrue();
    }

    @Test
    void markNotifiedOfAnUnknownJobFails() {
        assertThatThrownBy(() -> store.markNotified(newJob())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unknownJobIsNotFound() {
        assertThat(store.find(newJob())).isEmpty();
    }

    @Test
    void exactlyOneOfManyConcurrentClaimsWins() throws Exception {
        JobId id = newJob();
        int threads = 8;
        var start = new CountDownLatch(1);
        List<Future<ClaimResult>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return store.claim(id);
                }));
            }
            start.countDown();
            List<ClaimResult> results = new ArrayList<>();
            for (var f : futures) {
                results.add(f.get());
            }

            assertThat(results).filteredOn(ClaimResult.Claimed.class::isInstance).hasSize(1);
            assertThat(results).filteredOn(ClaimResult.InProgressElsewhere.class::isInstance).hasSize(threads - 1);
        }
    }
}
