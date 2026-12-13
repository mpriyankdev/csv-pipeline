package com.acmebank.csvconverter.s3;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * S3 client. Region, credentials and endpoint come from the SDK's standard sources (AWS_REGION, the Lambda
 * role, AWS_ENDPOINT_URL), so the same code runs on Floci and on real AWS (NFR7). Only path-style
 * addressing is switched on for Floci, where {@code <bucket>.floci} host names do not resolve.
 */
@Configuration(proxyBeanMethods = false)
public class S3Config {

    @Bean(destroyMethod = "close")
    S3Client s3Client(@Value("${app.s3.path-style:false}") boolean pathStyle) {
        return S3Client.builder()
                .httpClient(UrlConnectionHttpClient.create())
                .forcePathStyle(pathStyle)
                .build();
    }
}
