package com.acmebank.csvconverter.domain;

import java.util.Optional;

/**
 * What happened to one file. The caller decides what to store from it:
 * <ul>
 *   <li>{@link #hasLedgerOutput()}: upload the .psv</li>
 *   <li>{@link #hasRejectedOutput()}: upload the .rejected.csv (also when the status is FAILED because every
 *       row was invalid: the partner needs to know why)</li>
 * </ul>
 *
 * @param rowsRead      data rows read (header and blank lines not counted)
 * @param failureReason only for {@link ConversionStatus#FAILED}
 */
public record ConversionReport(ConversionStatus status, long rowsRead, long rowsValid, long rowsRejected,
                               Optional<String> failureReason) {

    static ConversionReport failed(String reason, long rowsRead, long rowsValid, long rowsRejected) {
        return new ConversionReport(ConversionStatus.FAILED, rowsRead, rowsValid, rowsRejected, Optional.of(reason));
    }

    public boolean hasLedgerOutput() {
        return status != ConversionStatus.FAILED;
    }

    public boolean hasRejectedOutput() {
        return rowsRejected > 0;
    }
}
