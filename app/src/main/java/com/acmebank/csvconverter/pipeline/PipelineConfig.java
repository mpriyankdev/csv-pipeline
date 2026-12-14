package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.domain.TransactionFileConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;

/** The domain and the lifecycle have no Spring annotations (ADR 0003); their objects are created here. */
@Configuration(proxyBeanMethods = false)
public class PipelineConfig {

    @Bean
    TransactionFileConverter transactionFileConverter() {
        return new TransactionFileConverter();
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    FileJobProcessor fileJobProcessor(JobStore jobs, ObjectStore objects, ResultPublisher publisher, JobMetrics metrics,
                                      TransactionFileConverter converter, JsonMapper json, Clock clock,
                                      @Value("${app.outbound-bucket}") String outboundBucket) {
        return new FileJobProcessor(jobs, objects, publisher, metrics, converter, json, clock, outboundBucket);
    }
}
