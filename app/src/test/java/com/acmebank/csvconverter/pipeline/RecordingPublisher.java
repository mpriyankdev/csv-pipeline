package com.acmebank.csvconverter.pipeline;

import java.util.ArrayList;
import java.util.List;

/** Remembers every published event, for assertions. */
public final class RecordingPublisher implements ResultPublisher {

    private final List<JobRecord> published = new ArrayList<>();

    @Override
    public synchronized void publish(JobRecord job) {
        if (job.outcome().isEmpty()) {
            throw new IllegalArgumentException("Job " + job.id() + " has no outcome yet"); // as SnsResultPublisher
        }
        published.add(job);
    }

    public synchronized List<JobRecord> published() {
        return List.copyOf(published);
    }
}
