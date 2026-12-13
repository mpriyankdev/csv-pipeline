package com.acmebank.csvconverter;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Spring Boot entry point. In Lambda, Spring Cloud Function's {@code FunctionInvoker} starts this
 * context once per container (cold start) and then calls the {@code processFileEvents} function
 * for every invocation.
 */
@SpringBootApplication
public class CsvConverterApplication {

    public static void main(String[] args) {
        SpringApplication.run(CsvConverterApplication.class, args);
    }
}
