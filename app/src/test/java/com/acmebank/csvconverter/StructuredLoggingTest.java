package com.acmebank.csvconverter;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.Test;
import org.springframework.boot.logging.logback.StructuredLogEncoder;
import org.springframework.core.env.Environment;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * NFR4: with the setting the deployed function gets from OpenTofu (LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs),
 * every line is one JSON object, and the logging context (jobId, objectKey, attempt, messageId) becomes fields
 * that CloudWatch Logs Insights can filter on: {@code filter jobId = "..."}. ECS nests dotted names
 * ({"log":{"level":...}}); Logs Insights flattens them again ({@code log.level}).
 *
 * <p>Spring Boot's own encoder, on a private Logback context: a second {@code @SpringBootTest} with other
 * logging properties would not reconfigure Logback (it is initialised once per JVM by the first cached context),
 * so such a test would pass or fail depending on test order.
 */
class StructuredLoggingTest {

    private static JsonNode encode(Map<String, String> mdc) {
        LoggerContext context = new LoggerContext();
        Environment environment = new MockEnvironment()
                .withProperty("spring.application.name", "csv-converter")
                .withProperty("spring.application.version", "0.1.99");
        context.putObject(Environment.class.getName(), environment);

        StructuredLogEncoder encoder = new StructuredLogEncoder();
        encoder.setFormat("ecs");
        encoder.setContext(context);
        encoder.start();

        LoggingEvent event = new LoggingEvent("probe", context.getLogger("com.acmebank.csvconverter.probe"),
                Level.INFO, "Converted {}", null, new Object[]{"s3://in/incoming/p1/a.csv"});
        event.setMDCPropertyMap(mdc);
        String line = new String(encoder.encode(event), StandardCharsets.UTF_8);
        assertThat(line).as("one line per event").endsWith("\n").doesNotContain("\n\n");
        return JsonMapper.builder().build().readTree(line);
    }

    @Test
    void eachLineIsJsonWithTheFileContextAsFields() {
        JsonNode json = encode(Map.of("jobId", "in/incoming/p1/a.csv#etag1", "objectKey", "incoming/p1/a.csv",
                "attempt", "2", "messageId", "m-1"));

        assertThat(json.path("message").asString()).isEqualTo("Converted s3://in/incoming/p1/a.csv");
        assertThat(json.at("/log/level").asString()).isEqualTo("INFO");
        assertThat(json.path("jobId").asString()).isEqualTo("in/incoming/p1/a.csv#etag1");
        assertThat(json.path("objectKey").asString()).isEqualTo("incoming/p1/a.csv");
        assertThat(json.path("attempt").asString()).isEqualTo("2");
        assertThat(json.path("messageId").asString()).isEqualTo("m-1");
    }

    @Test
    void eachLineNamesTheReleaseThatWroteIt() {
        // spring.application.version = the jar manifest's Implementation-Version (the CI release version)
        JsonNode json = encode(Map.of());

        assertThat(json.at("/service/name").asString()).isEqualTo("csv-converter");
        assertThat(json.at("/service/version").asString()).isEqualTo("0.1.99");
    }
}
