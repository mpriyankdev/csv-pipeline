package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.pipeline.JobId;
import com.acmebank.csvconverter.pipeline.JobStore;
import com.acmebank.csvconverter.pipeline.JobStoreContract;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** DynamoDbJobStore against DynamoDB on Floci: the full JobStore contract, plus the stored item layout. */
class DynamoDbJobStoreIT extends JobStoreContract {

    private static final String TABLE = "it-file-jobs";
    private static DynamoDbClient dynamo;

    @BeforeAll
    static void createTable() {
        dynamo = FlociContainer.dynamoDb();
        // same definition as infra/envs/local (on-demand, partition key jobId)
        dynamo.createTable(b -> b.tableName(TABLE)
                .billingMode(BillingMode.PAY_PER_REQUEST)
                .attributeDefinitions(a -> a.attributeName("jobId").attributeType(ScalarAttributeType.S))
                .keySchema(k -> k.attributeName("jobId").keyType(KeyType.HASH)));
        dynamo.waiter().waitUntilTableExists(b -> b.tableName(TABLE));
    }

    @Override
    protected JobStore createStore(Duration lease, Clock clock) {
        return new DynamoDbJobStore(dynamo, TABLE, lease, clock);
    }

    /** What operators see in the console / CLI: readable timestamps, the S3 coordinates as separate fields. */
    @Test
    void storedItemIsReadableForOperators() {
        JobId id = new JobId("in", "incoming/layout.csv", "abc123");
        store.claim(id);

        Map<String, AttributeValue> item = dynamo.getItem(b -> b.tableName(TABLE)
                .key(Map.of("jobId", AttributeValue.fromS("in/incoming/layout.csv#abc123")))).item();

        assertThat(item.get("bucket").s()).isEqualTo("in");
        assertThat(item.get("objectKey").s()).isEqualTo("incoming/layout.csv");
        assertThat(item.get("etag").s()).isEqualTo("abc123");
        assertThat(item.get("status").s()).isEqualTo("IN_PROGRESS");
        assertThat(item.get("startedAt").s()).isEqualTo("2026-12-13T10:00:00Z");
        assertThat(item.get("leaseUntil").n()).isEqualTo("1797156090000"); // 10:01:30Z in epoch millis
    }
}
