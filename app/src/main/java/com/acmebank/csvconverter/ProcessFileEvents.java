package com.acmebank.csvconverter;

import com.acmebank.csvconverter.pipeline.DeadLetters;
import com.acmebank.csvconverter.pipeline.FileProcessor;
import com.acmebank.csvconverter.pipeline.RetryLaterException;
import com.acmebank.csvconverter.s3.S3EventParser;
import com.acmebank.csvconverter.s3.UnreadableMessageException;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * The Lambda's business entry point, exposed as the Spring Cloud Function {@code processFileEvents}.
 *
 * <p>Each SQS message is handled independently. A failing message is returned in
 * {@link SQSBatchResponse#getBatchItemFailures()} ({@code ReportBatchItemFailures}, ADR 0001):
 * only that message becomes visible again and is retried (then DLQ), the others are deleted.
 * A message that can never be processed (not a readable S3 notification) is not retried: it goes straight
 * to the dead-letter queue (ADR 0016).
 */
@Component("processFileEvents")
public class ProcessFileEvents implements Function<SQSEvent, SQSBatchResponse> {

    private static final Logger log = LoggerFactory.getLogger(ProcessFileEvents.class);
    static final String MDC_MESSAGE_ID = "messageId";

    private final S3EventParser parser;
    private final DeadLetters deadLetters;
    private final FileProcessor processor;

    public ProcessFileEvents(S3EventParser parser, DeadLetters deadLetters, FileProcessor processor) {
        this.parser = parser;
        this.deadLetters = deadLetters;
        this.processor = processor;
    }

    @Override
    public SQSBatchResponse apply(SQSEvent event) {
        List<SQSBatchResponse.BatchItemFailure> failures = new ArrayList<>();
        for (SQSEvent.SQSMessage message : event.getRecords()) {
            // One delivery of one notification: tells retries of the same file apart in the logs (NFR4).
            // Opened outside the try below, so the error lines in its catch blocks carry it too.
            try (var messageId = MDC.putCloseable(MDC_MESSAGE_ID, message.getMessageId())) {
                if (!handle(message)) {
                    failures.add(new SQSBatchResponse.BatchItemFailure(message.getMessageId()));
                }
            }
        }
        return new SQSBatchResponse(failures);
    }

    /** @return true if SQS may delete the message, false to have it delivered again */
    private boolean handle(SQSEvent.SQSMessage message) {
        try {
            var objects = parser.parse(message.getBody());
            if (objects.isEmpty()) {
                log.info("Message {}: no new objects (e.g. s3:TestEvent), nothing to do", message.getMessageId());
            }
            objects.forEach(processor::process);
            return true;
        } catch (UnreadableMessageException e) {
            return deadLetter(message, e);
        } catch (RetryLaterException e) {
            log.info("Message {}: {}", message.getMessageId(), e.getMessage()); // expected, no stack trace
            return false;
        } catch (RuntimeException e) {
            log.error("Message {} failed, will be retried", message.getMessageId(), e);
            return false;
        }
    }

    /** A message that can never be processed: straight to the DLQ instead of three useless deliveries. */
    private boolean deadLetter(SQSEvent.SQSMessage message, UnreadableMessageException unreadable) {
        try {
            deadLetters.send(message.getBody(), message.getMessageId(), unreadable.getMessage());
            log.error("Message {} can never be processed, sent to the dead-letter queue: {}", message.getMessageId(),
                    unreadable.getMessage());
            return true;
        } catch (RuntimeException e) {
            // Never lost: the normal path takes over (3 deliveries, then SQS moves it to the DLQ itself).
            log.error("Message {} can never be processed ({}), and the dead-letter queue is unreachable: retried",
                    message.getMessageId(), unreadable.getMessage(), e);
            return false;
        }
    }
}
