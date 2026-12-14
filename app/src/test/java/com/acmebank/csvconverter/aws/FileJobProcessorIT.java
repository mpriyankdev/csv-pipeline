package com.acmebank.csvconverter.aws;

import com.acmebank.csvconverter.domain.TransactionFileConverter;
import com.acmebank.csvconverter.pipeline.FileJobProcessor;
import com.acmebank.csvconverter.pipeline.IncomingFile;
import com.acmebank.csvconverter.pipeline.JobId;
import com.acmebank.csvconverter.pipeline.JobMetrics;
import com.acmebank.csvconverter.pipeline.JobRecord;
import com.acmebank.csvconverter.pipeline.JobStatus;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.cloudwatch.model.Datapoint;
import software.amazon.awssdk.services.cloudwatch.model.Statistic;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.sns.SnsClient;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The whole lifecycle with the real adapters on Floci: S3 + DynamoDB + SNS, golden file in, golden files out. */
class FileJobProcessorIT {

    private static final String IN = "it-lifecycle-in";
    private static final String OUT = "it-lifecycle-out";
    private static final String TABLE = "it-lifecycle-jobs";
    private static S3Client s3;
    private static DynamoDbJobStore jobs;
    private static FileJobProcessor processor;
    private static final String METRICS_NAMESPACE = "IT/Lifecycle";
    private static final String FUNCTION = "it-lifecycle-" + UUID.randomUUID();

    @BeforeAll
    static void setUp() {
        s3 = FlociContainer.s3();
        s3.createBucket(b -> b.bucket(IN));
        s3.createBucket(b -> b.bucket(OUT));
        DynamoDbClient dynamo = FlociContainer.dynamoDb();
        dynamo.createTable(b -> b.tableName(TABLE).billingMode(BillingMode.PAY_PER_REQUEST)
                .attributeDefinitions(a -> a.attributeName("jobId").attributeType(ScalarAttributeType.S))
                .keySchema(k -> k.attributeName("jobId").keyType(KeyType.HASH)));
        dynamo.waiter().waitUntilTableExists(b -> b.tableName(TABLE));
        SnsClient sns = FlociContainer.sns();
        String topicArn = sns.createTopic(b -> b.name("it-lifecycle-results")).topicArn();

        JsonMapper json = JsonMapper.builder().build();
        jobs = new DynamoDbJobStore(dynamo, TABLE, Duration.ofSeconds(90), Clock.systemUTC());
        processor = new FileJobProcessor(jobs, new S3ObjectStore(s3), new SnsResultPublisher(sns, topicArn, json),
                new CloudWatchJobMetrics(FlociContainer.cloudWatch(), METRICS_NAMESPACE, FUNCTION), new TransactionFileConverter(), json, Clock.systemUTC(), OUT);
    }

    private static byte[] golden(String path) throws IOException {
        try (InputStream in = FileJobProcessorIT.class.getResourceAsStream("/golden/" + path)) {
            return in.readAllBytes();
        }
    }

    private static byte[] read(String bucket, String key) {
        return s3.getObjectAsBytes(b -> b.bucket(bucket).key(key)).asByteArray();
    }

    @Test
    void goldenFileEndToEndThenDuplicateIsSkipped() throws IOException {
        String run = UUID.randomUUID().toString();
        String key = "incoming/" + run + "/transactions.csv";
        String etag = s3.putObject(b -> b.bucket(IN).key(key), RequestBody.fromBytes(golden("mixed/input.csv"))).eTag();
        var file = new IncomingFile(new JobId(IN, key, etag), Instant.parse("2026-12-13T10:00:00Z"));

        processor.process(file);
        processor.process(file); // duplicate delivery

        assertThat(read(OUT, "processed/" + run + "/transactions.psv")).isEqualTo(golden("mixed/expected.psv"));
        assertThat(read(OUT, "rejected/" + run + "/transactions.rejected.csv")).isEqualTo(golden("mixed/expected.rejected.csv"));
        assertThat(s3.listObjectsV2(b -> b.bucket(IN)).contents()).extracting(S3Object::key)
                .contains("archive/2026-12-13/" + file.id().etag() + "/" + run + "/transactions.csv")
                .doesNotContain(key);
        JobRecord job = jobs.find(file.id()).orElseThrow();
        assertThat(job.status()).isEqualTo(JobStatus.PARTIALLY_SUCCEEDED);
        assertThat(job.attempt()).isEqualTo(1);
        assertThat(job.notified()).isTrue();
        // Two deliveries, one finished file: the duplicate is not new work.
        assertThat(metricSum(JobMetrics.FILES_PROCESSED)).isEqualTo(1);
        assertThat(metricSum(JobMetrics.ROWS_REJECTED)).isEqualTo(job.outcome().orElseThrow().rowsRejected());
    }

    private static double metricSum(String metricName) {
        Instant now = Instant.now();
        return FlociContainer.cloudWatch().getMetricStatistics(b -> b.namespace(METRICS_NAMESPACE).metricName(metricName)
                        .dimensions(d -> d.name(CloudWatchJobMetrics.FUNCTION_NAME_DIMENSION).value(FUNCTION))
                        .startTime(now.minusSeconds(600)).endTime(now.plusSeconds(300)).period(60)
                        .statistics(Statistic.SUM))
                .datapoints().stream().mapToDouble(Datapoint::sum).sum();
    }

    /** A multi-part ledger (> 8 MiB) through the real streaming upload. */
    @Test
    void largeFileStreamsThroughMultipartUpload() {
        String key = "incoming/" + UUID.randomUUID() + "/large.csv";
        StringBuilder csv = new StringBuilder("transaction_id,account_iban,booking_date,value_date,amount,currency,"
                + "direction,counterparty_name,reference\n");
        int rows = 120_000; // ~13 MB in, ~12 MB out: two parts
        for (int i = 0; i < rows; i++) {
            csv.append("TX-").append(String.format("%08d", i))
                    .append(",DE89370400440532013000,2026-12-01,2026-12-02,").append(i % 1000 + 1)
                    .append(".50,EUR,CREDIT,Counterparty ").append(i).append(",Invoice ").append(i).append('\n');
        }
        String etag = s3.putObject(b -> b.bucket(IN).key(key), RequestBody.fromString(csv.toString())).eTag();
        var file = new IncomingFile(new JobId(IN, key, etag), Instant.now());

        processor.process(file);

        JobRecord job = jobs.find(file.id()).orElseThrow();
        assertThat(job.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(job.outcome().orElseThrow().rowsValid()).isEqualTo(rows);
        String ledgerKey = key.replace("incoming/", "processed/").replace(".csv", ".psv");
        long size = s3.headObject(b -> b.bucket(OUT).key(ledgerKey)).contentLength();
        assertThat(size).isGreaterThan(8L * 1024 * 1024);
        assertThat(new String(read(OUT, ledgerKey), java.nio.charset.StandardCharsets.UTF_8).lines().count())
                .isEqualTo(rows + 1L);
    }
}
