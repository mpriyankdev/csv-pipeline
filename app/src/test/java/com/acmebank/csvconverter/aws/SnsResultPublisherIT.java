package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.JobId;
import com.acmebank.csvconverter.pipeline.JobOutcome;
import com.acmebank.csvconverter.pipeline.JobRecord;
import com.acmebank.csvconverter.pipeline.JobStatus;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** Same topology as infra/envs/local: topic file-processing-results -> SQS subscriber results-audit. */
class SnsResultPublisherIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static SqsClient sqs;
    private static String queueUrl;
    private static SnsResultPublisher publisher;

    @BeforeAll
    static void createTopicAndSubscriber() {
        SnsClient sns = FlociContainer.sns();
        sqs = FlociContainer.sqs();
        String topicArn = sns.createTopic(b -> b.name("it-file-processing-results")).topicArn();
        queueUrl = sqs.createQueue(b -> b.queueName("it-results-audit")).queueUrl();
        String queueArn = sqs.getQueueAttributes(b -> b.queueUrl(queueUrl)
                .attributeNames(QueueAttributeName.QUEUE_ARN)).attributes().get(QueueAttributeName.QUEUE_ARN);
        sns.subscribe(b -> b.topicArn(topicArn).protocol("sqs").endpoint(queueArn));
        publisher = new SnsResultPublisher(sns, topicArn, JSON);
    }

    @Test
    void subscriberReceivesTheEventWithTheStatusAttribute() {
        var outcome = new JobOutcome(JobStatus.PARTIALLY_SUCCEEDED, 8, 3, 5, Optional.empty(),
                Map.of("ledger", "s3://out/processed/a.psv"));
        var job = new JobRecord(new JobId("in", "incoming/a.csv", "abc"), outcome.status(), 1,
                Instant.parse("2026-12-13T10:00:00Z"), Optional.empty(),
                Optional.of(Instant.parse("2026-12-13T10:00:07Z")), Optional.of(outcome), false);

        publisher.publish(job);

        Message received = receiveOne();
        // SNS wraps the event in its envelope (no raw delivery): useful for audit (MessageId, Timestamp, TopicArn)
        JsonNode envelope = JSON.readTree(received.body());
        assertThat(envelope.path("Type").asString()).isEqualTo("Notification");
        assertThat(envelope.path("Subject").asString()).isEqualTo("file-processing-result");
        assertThat(envelope.path("MessageAttributes").path("status").path("Value").asString())
                .isEqualTo("PARTIALLY_SUCCEEDED");
        JsonNode event = JSON.readTree(envelope.path("Message").asString());
        assertThat(event.path("jobId").asString()).isEqualTo("in/incoming/a.csv#abc");
        assertThat(event.path("rowsRejected").asLong()).isEqualTo(5);
    }

    private static Message receiveOne() {
        for (int i = 0; i < 5; i++) { // delivery is asynchronous
            List<Message> messages = sqs.receiveMessage(b -> b.queueUrl(queueUrl).waitTimeSeconds(2)
                    .maxNumberOfMessages(1)).messages();
            if (!messages.isEmpty()) {
                sqs.deleteMessage(b -> b.queueUrl(queueUrl).receiptHandle(messages.getFirst().receiptHandle()));
                return messages.getFirst();
            }
        }
        throw new AssertionError("No message arrived in the subscriber queue");
    }
}
