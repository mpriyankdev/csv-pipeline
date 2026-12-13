package com.acmebank.csvconverter.domain;

import java.util.Arrays;
import java.util.Optional;

/**
 * The columns of a partner transaction file, in canonical (output) order. Required columns are the coded
 * ones (ids, dates, amounts, codes); the two optional ones are free text.
 */
public enum Column {
    TRANSACTION_ID("transaction_id", true),
    ACCOUNT_IBAN("account_iban", true),
    BOOKING_DATE("booking_date", true),
    VALUE_DATE("value_date", true),
    AMOUNT("amount", true),
    CURRENCY("currency", true),
    DIRECTION("direction", true),
    COUNTERPARTY_NAME("counterparty_name", false),
    REFERENCE("reference", false);

    private final String headerName;
    private final boolean required;

    Column(String headerName, boolean required) {
        this.headerName = headerName;
        this.required = required;
    }

    public String headerName() {
        return headerName;
    }

    /** Required, coded value: must be present and is never trimmed or normalised. */
    public boolean required() {
        return required;
    }

    static Optional<Column> byHeaderName(String name) {
        return Arrays.stream(values()).filter(c -> c.headerName.equals(name)).findFirst();
    }
}
