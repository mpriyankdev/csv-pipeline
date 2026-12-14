package com.acmebank.csvconverter.pipeline;

/**
 * Where messages go that can never be processed (ADR 0016): an SQS body that is not a readable S3
 * notification. Retrying them only wastes three invocations and ~54 minutes before SQS moves them to the DLQ
 * itself, so the handler puts them there at once. The DLQ alarm then fires within minutes, and the original
 * body is kept for whoever investigates.
 */
public interface DeadLetters {

    /** Message attribute with the reason the message could not be processed. */
    String REASON_ATTRIBUTE = "poisonReason";
    /** Message attribute with the id the message had in the source queue (as logged by the handler). */
    String ORIGINAL_MESSAGE_ID_ATTRIBUTE = "originalMessageId";

    /**
     * @param body              the message body, unchanged
     * @param originalMessageId its id in the source queue
     * @param reason            why it can never be processed
     */
    void send(String body, String originalMessageId, String reason);
}
