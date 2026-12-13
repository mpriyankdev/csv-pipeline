package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.s3.S3ObjectRef;

/** Processes one input file. Throwing means "retry this file" (the SQS message is reported as failed). */
@FunctionalInterface
public interface FileProcessor {

    void process(S3ObjectRef input);
}
