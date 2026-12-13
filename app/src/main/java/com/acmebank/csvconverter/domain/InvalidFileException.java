package com.acmebank.csvconverter.domain;

/** The file as a whole cannot be processed (FR7): reported as status FAILED, never retried. */
final class InvalidFileException extends RuntimeException {

    InvalidFileException(String reason) {
        super(reason, null, false, false); // no stack trace: this is an expected business outcome
    }
}
