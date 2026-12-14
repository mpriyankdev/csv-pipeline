package com.acmebank.csvconverter;

import com.acmebank.csvconverter.pipeline.FileJobProcessor;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.function.context.FunctionCatalog;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.util.function.Function;

import static com.acmebank.csvconverter.TestEvents.S3_TEST_EVENT;
import static com.acmebank.csvconverter.TestEvents.message;
import static com.acmebank.csvconverter.TestEvents.sqsEvent;
import static org.assertj.core.api.Assertions.assertThat;

/** Wiring test: the Spring context starts and Spring Cloud Function exposes our function by name. */
@SpringBootTest(properties = {
        "app.outbound-bucket=test-outbound",
        "app.jobs-table=test-jobs",
        "app.results-topic-arn=arn:aws:sns:us-east-1:000000000000:test-results",
        "app.metrics-namespace=Test/CsvConverter",
        "app.dead-letter-queue-url=https://sqs.us-east-1.amazonaws.com/000000000000/test-dlq"})
class CsvConverterApplicationTests {

    @MockitoBean
    SqsClient sqs;

    @MockitoBean
    S3Client s3;

    @MockitoBean
    DynamoDbClient dynamo;

    @MockitoBean
    SnsClient sns;

    @MockitoBean
    CloudWatchClient cloudWatch;

    @Autowired
    FunctionCatalog catalog;

    @Autowired
    ApplicationContext context;

    @Test
    void exposesProcessFileEventsFunction() {
        Function<SQSEvent, SQSBatchResponse> function = catalog.lookup("processFileEvents");

        assertThat(function).isNotNull();
        var response = function.apply(sqsEvent(message("t1", S3_TEST_EVENT)));
        assertThat(response.getBatchItemFailures()).isEmpty();
    }

    @Test
    void anUnreadableMessageIsSentToTheConfiguredDeadLetterQueue() {
        Function<SQSEvent, SQSBatchResponse> function = catalog.lookup("processFileEvents");

        var response = function.apply(sqsEvent(message("poison-1", "not json")));

        assertThat(response.getBatchItemFailures()).isEmpty();
        var request = org.mockito.ArgumentCaptor.forClass(java.util.function.Consumer.class);
        org.mockito.Mockito.verify(sqs).sendMessage(request.capture());
        var builder = software.amazon.awssdk.services.sqs.model.SendMessageRequest.builder();
        @SuppressWarnings("unchecked")
        var configure = (java.util.function.Consumer<software.amazon.awssdk.services.sqs.model.SendMessageRequest.Builder>) request.getValue();
        configure.accept(builder);
        assertThat(builder.build().queueUrl()).isEqualTo("https://sqs.us-east-1.amazonaws.com/000000000000/test-dlq");
        assertThat(builder.build().messageBody()).isEqualTo("not json");
    }

    @Test
    void theWholeSqsEventIsNotLogged() {
        // AWSLambdaUtils logs "Received: {whole event}" at INFO on every invocation (application.properties).
        assertThat(org.slf4j.LoggerFactory.getLogger("org.springframework.cloud.function.adapter.aws.AWSLambdaUtils")
                .isInfoEnabled()).isFalse();
    }

    @Test
    void theJobLifecycleIsTheFileProcessor() {
        assertThat(context.getBeansOfType(com.acmebank.csvconverter.pipeline.FileProcessor.class).values())
                .singleElement().isInstanceOf(FileJobProcessor.class);
    }
}
