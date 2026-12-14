package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.DeadLetters;
import com.acmebank.csvconverter.pipeline.JobMetrics;
import com.acmebank.csvconverter.pipeline.JobStore;
import com.acmebank.csvconverter.pipeline.ObjectStore;
import com.acmebank.csvconverter.pipeline.ResultPublisher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;

/**
 * The only place the AWS SDK meets Spring. Region, credentials and endpoint come from the SDK's standard
 * sources (AWS_REGION, the Lambda role, AWS_ENDPOINT_URL), so the same code runs on Floci and on real AWS
 * (NFR7). Only S3 path-style addressing is switched on for Floci, where {@code <bucket>.floci} does not resolve.
 */
@Configuration(proxyBeanMethods = false)
public class AwsConfig {

    @Bean(destroyMethod = "close")
    S3Client s3Client(@Value("${app.s3.path-style:false}") boolean pathStyle) {
        return S3Client.builder().httpClient(UrlConnectionHttpClient.create()).forcePathStyle(pathStyle).build();
    }

    @Bean(destroyMethod = "close")
    DynamoDbClient dynamoDbClient() {
        return DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    }

    @Bean(destroyMethod = "close")
    SnsClient snsClient() {
        return SnsClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    }

    @Bean(destroyMethod = "close")
    CloudWatchClient cloudWatchClient() {
        return CloudWatchClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    }

    @Bean(destroyMethod = "close")
    SqsClient sqsClient() {
        return SqsClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    }

    @Bean
    DeadLetters deadLetters(SqsClient sqs, @Value("${app.dead-letter-queue-url}") String queueUrl) {
        return new SqsDeadLetters(sqs, required(queueUrl, "app.dead-letter-queue-url (env DEAD_LETTER_QUEUE_URL)"));
    }

    @Bean
    ObjectStore objectStore(S3Client s3) {
        return new S3ObjectStore(s3);
    }

    @Bean
    JobStore jobStore(DynamoDbClient dynamo, @Value("${app.jobs-table}") String table,
                      @Value("${app.job-lease-seconds}") long leaseSeconds, Clock clock) {
        return new DynamoDbJobStore(dynamo, required(table, "app.jobs-table (env JOBS_TABLE)"),
                Duration.ofSeconds(leaseSeconds), clock);
    }

    @Bean
    ResultPublisher resultPublisher(SnsClient sns, @Value("${app.results-topic-arn}") String topicArn,
                                    JsonMapper json) {
        return new SnsResultPublisher(sns, required(topicArn, "app.results-topic-arn (env RESULTS_TOPIC_ARN)"), json);
    }

    @Bean
    JobMetrics jobMetrics(CloudWatchClient cloudWatch, @Value("${app.metrics-namespace}") String namespace,
                          @Value("${app.function-name}") String functionName) {
        return new CloudWatchJobMetrics(cloudWatch, required(namespace, "app.metrics-namespace (env METRICS_NAMESPACE)"),
                functionName);
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " must be set");
        }
        return value;
    }
}
