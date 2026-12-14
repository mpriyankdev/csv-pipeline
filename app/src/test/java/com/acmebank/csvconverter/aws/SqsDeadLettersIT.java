package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.DeadLetters;
import com.acmebank.csvconverter.pipeline.DeadLettersContract;
import com.acmebank.csvconverter.pipeline.InMemoryDeadLetters;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** SqsDeadLetters against SQS on Floci: the full DeadLetters contract. */
class SqsDeadLettersIT extends DeadLettersContract {

    private static final SqsClient SQS = FlociContainer.sqs();
    private String queueUrl;

    @Override
    protected DeadLetters createDeadLetters() {
        queueUrl = SQS.createQueue(b -> b.queueName("it-dlq-" + UUID.randomUUID())).queueUrl();
        return new SqsDeadLetters(SQS, queueUrl);
    }

    @Override
    protected List<InMemoryDeadLetters.Sent> drain() {
        List<InMemoryDeadLetters.Sent> all = new ArrayList<>();
        for (int empty = 0; empty < 2; ) {
            List<Message> batch = SQS.receiveMessage(b -> b.queueUrl(queueUrl).maxNumberOfMessages(10)
                    .waitTimeSeconds(1).messageAttributeNames("All")).messages();
            if (batch.isEmpty()) {
                empty++;
                continue;
            }
            for (Message m : batch) {
                all.add(new InMemoryDeadLetters.Sent(m.body(),
                        m.messageAttributes().get(DeadLetters.ORIGINAL_MESSAGE_ID_ATTRIBUTE).stringValue(),
                        m.messageAttributes().get(DeadLetters.REASON_ATTRIBUTE).stringValue()));
                SQS.deleteMessage(b -> b.queueUrl(queueUrl).receiptHandle(m.receiptHandle()));
            }
        }
        return all;
    }
}
