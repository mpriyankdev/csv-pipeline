package com.acmebank.csvconverter.pipeline;

import java.time.Clock;
import java.time.Duration;

/** The fake used by lifecycle tests satisfies the JobStore contract. */
class InMemoryJobStoreTest extends JobStoreContract {

    @Override
    protected JobStore createStore(Duration lease, Clock clock) {
        return new InMemoryJobStore(lease, clock);
    }
}
