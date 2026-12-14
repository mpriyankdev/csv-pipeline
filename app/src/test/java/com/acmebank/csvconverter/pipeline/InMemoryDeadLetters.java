package com.acmebank.csvconverter.pipeline;

import java.util.ArrayList;
import java.util.List;

/** In-memory {@link DeadLetters}; passes the same contract as the SQS adapter. Not thread-safe. */
public final class InMemoryDeadLetters implements DeadLetters {

    /** One dead-lettered message. */
    public record Sent(String body, String originalMessageId, String reason) {
    }

    private final List<Sent> sent = new ArrayList<>();

    @Override
    public void send(String body, String originalMessageId, String reason) {
        sent.add(new Sent(body, originalMessageId, reason));
    }

    public List<Sent> sent() {
        return List.copyOf(sent);
    }
}
