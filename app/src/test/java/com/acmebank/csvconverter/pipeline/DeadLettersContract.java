package com.acmebank.csvconverter.pipeline;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The behaviour every {@link DeadLetters} must have (ADR 0016): what was sent can be found in the queue with
 * its body unchanged, its reason and its original message id. Run against the fake and against SQS on Floci.
 */
public abstract class DeadLettersContract {

    private DeadLetters deadLetters;

    /** A new, empty dead-letter queue per test. */
    protected abstract DeadLetters createDeadLetters();

    /** Everything now in that queue (consumed). */
    protected abstract List<InMemoryDeadLetters.Sent> drain();

    @BeforeEach
    void setUpDeadLetters() {
        deadLetters = createDeadLetters();
    }

    @Test
    void theMessageArrivesUnchangedWithItsReasonAndOriginalId() {
        deadLetters.send("not json", "m-1", "Message body is not JSON");

        assertThat(drain()).containsExactly(new InMemoryDeadLetters.Sent("not json", "m-1", "Message body is not JSON"));
    }

    @Test
    void anyBodyIsKeptAsItWas() {
        // whatever arrived, even odd bytes, is the evidence: it must not be "cleaned"
        String odd = "{\"Records\": 1}\n\tümlaut | pipe \"quotes\" " + "x".repeat(10_000);

        deadLetters.send(odd, "m-2", "Not an S3 event notification");

        assertThat(drain()).extracting(InMemoryDeadLetters.Sent::body).containsExactly(odd);
    }

    @Test
    void eachMessageIsKeptSeparately() {
        deadLetters.send("a", "m-a", "reason a");
        deadLetters.send("b", "m-b", "reason b");

        assertThat(drain()).extracting(InMemoryDeadLetters.Sent::originalMessageId).containsExactlyInAnyOrder("m-a", "m-b");
    }
}
