package com.acmebank.csvconverter;

import com.acmebank.csvconverter.pipeline.FileProcessor;
import com.acmebank.csvconverter.pipeline.RetryLaterException;
import com.acmebank.csvconverter.s3.S3EventParser;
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
 */
@Component("processFileEvents")
public class ProcessFileEvents implements Function<SQSEvent, SQSBatchResponse> {

    private static final Logger log = LoggerFactory.getLogger(ProcessFileEvents.class);
    static final String MDC_MESSAGE_ID = "messageId";

    private final S3EventParser parser;
    private final FileProcessor processor;

    public ProcessFileEvents(S3EventParser parser, FileProcessor processor) {
        this.parser = parser;
        this.processor = processor;
    }

    @Override
    public SQSBatchResponse apply(SQSEvent event) {
        List<SQSBatchResponse.BatchItemFailure> failures = new ArrayList<>();
        for (SQSEvent.SQSMessage message : event.getRecords()) {
            // One delivery of one notification: tells retries of the same file apart in the logs (NFR4).
            try (var messageId = MDC.putCloseable(MDC_MESSAGE_ID, message.getMessageId())) {
                var objects = parser.parse(message.getBody());
                if (objects.isEmpty()) {
                    log.info("Message {}: no new objects (e.g. s3:TestEvent), nothing to do", message.getMessageId());
                }
                objects.forEach(processor::process);
            } catch (RetryLaterException e) {
                log.info("Message {}: {}", message.getMessageId(), e.getMessage()); // expected, no stack trace
                failures.add(new SQSBatchResponse.BatchItemFailure(message.getMessageId()));
            } catch (RuntimeException e) {
                log.error("Message {} failed, will be retried", message.getMessageId(), e);
                failures.add(new SQSBatchResponse.BatchItemFailure(message.getMessageId()));
            }
        }
        return new SQSBatchResponse(failures);
    }
}
