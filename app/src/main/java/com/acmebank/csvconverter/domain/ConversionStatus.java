package com.acmebank.csvconverter.domain;

/** Outcome of one file (FR5). */
public enum ConversionStatus {
    /** Every row valid. */
    SUCCEEDED,
    /** At least one valid and at least one rejected row (ADR 0004). */
    PARTIALLY_SUCCEEDED,
    /** Nothing for the ledger: unreadable, bad header, no data rows, or no valid rows (FR7). */
    FAILED
}
