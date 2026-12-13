package com.acmebank.csvconverter;

import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.function.context.FunctionCatalog;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import software.amazon.awssdk.services.s3.S3Client;

import java.util.function.Function;

import static com.acmebank.csvconverter.TestEvents.S3_TEST_EVENT;
import static com.acmebank.csvconverter.TestEvents.message;
import static com.acmebank.csvconverter.TestEvents.sqsEvent;
import static org.assertj.core.api.Assertions.assertThat;

/** Wiring test: the Spring context starts and Spring Cloud Function exposes our function by name. */
@SpringBootTest(properties = "app.outbound-bucket=test-outbound")
class CsvConverterApplicationTests {

    @MockitoBean
    S3Client s3;

    @Autowired
    FunctionCatalog catalog;

    @Test
    void exposesProcessFileEventsFunction() {
        Function<SQSEvent, SQSBatchResponse> function = catalog.lookup("processFileEvents");

        assertThat(function).isNotNull();
        var response = function.apply(sqsEvent(message("t1", S3_TEST_EVENT)));
        assertThat(response.getBatchItemFailures()).isEmpty();
    }
}
