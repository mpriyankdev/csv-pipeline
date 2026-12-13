package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.domain.TransactionFileConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The domain has no Spring annotations (ADR 0003); its objects are created here. */
@Configuration(proxyBeanMethods = false)
public class PipelineConfig {

    @Bean
    TransactionFileConverter transactionFileConverter() {
        return new TransactionFileConverter();
    }
}
