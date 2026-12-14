package com.acmebank.csvconverter.s3;

/**
 * The SQS message body is not a readable S3 event notification, and never will be: retrying cannot help.
 * The handler sends such messages straight to the dead-letter queue (ADR 0016). Everything else that fails
 * (an AWS call, a bug while converting) is retried as usual: from inside, "temporary" and "permanent" look
 * the same there.
 */
public class UnreadableMessageException extends RuntimeException {

    public UnreadableMessageException(String message) {
        super(message);
    }

    public UnreadableMessageException(String message, Throwable cause) {
        super(message, cause);
    }
}
