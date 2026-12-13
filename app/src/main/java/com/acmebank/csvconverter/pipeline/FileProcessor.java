package com.acmebank.csvconverter.pipeline;

/** Processes one input file. Throwing means "retry this file" (the SQS message is reported as failed). */
@FunctionalInterface
public interface FileProcessor {

    void process(IncomingFile file);
}
