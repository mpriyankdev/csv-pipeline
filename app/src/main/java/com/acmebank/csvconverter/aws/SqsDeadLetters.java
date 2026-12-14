package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.DeadLetters;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;

import java.util.Map;

/**
 * Sends a poison message to the file-events DLQ (ADR 0016). The body is kept as it was; the reason and the
 * original message id travel as message attributes, so whoever looks at the DLQ sees why without the logs.
 * The only SQS call the function makes; its IAM permission is limited to this one queue.
 */
public final class SqsDeadLetters implements DeadLetters {

    private final SqsClient sqs;
    private final String queueUrl;

    public SqsDeadLetters(SqsClient sqs, String queueUrl) {
        this.sqs = sqs;
        this.queueUrl = queueUrl;
    }

    @Override
    public void send(String body, String originalMessageId, String reason) {
        sqs.sendMessage(b -> b.queueUrl(queueUrl).messageBody(body).messageAttributes(Map.of(
                REASON_ATTRIBUTE, text(reason),
                ORIGINAL_MESSAGE_ID_ATTRIBUTE, text(originalMessageId))));
    }

    private static MessageAttributeValue text(String value) {
        // SQS rejects empty attribute values; a reason is never empty, an id from a test might be
        return MessageAttributeValue.builder().dataType("String").stringValue(value.isEmpty() ? "-" : value).build();
    }
}
