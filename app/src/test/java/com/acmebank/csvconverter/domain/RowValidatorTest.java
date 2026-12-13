package com.acmebank.csvconverter.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class RowValidatorTest {

    private final RowValidator validator = new RowValidator();

    /** A fully valid row; each test changes one column. */
    static String[] validRow() {
        return new String[]{"TX-0001-AB", "DE89370400440532013000", "2026-12-13", "2026-12-13",
                "100.50", "EUR", "CREDIT", "Acme, Ltd", "INV-1"};
    }

    static String[] with(Column column, String value) {
        String[] row = validRow();
        row[column.ordinal()] = value;
        return row;
    }

    @Test
    void validRowHasNoReasons() {
        assertThat(validator.validate(validRow())).isEmpty();
    }

    @Test
    void optionalFreeTextMayBeEmptyOrContainAnything() {
        var row = with(Column.COUNTERPARTY_NAME, "");
        row[Column.REFERENCE.ordinal()] = "  padded | with \"quotes\"\nand a newline ";

        assertThat(validator.validate(row)).isEmpty();
    }

    @ParameterizedTest(name = "{0} = ''{1}'' is valid")
    @CsvSource(delimiter = ';', value = {
            "TRANSACTION_ID; ABCDEFGH",                              // 8 chars: minimum
            "TRANSACTION_ID; 123456789012345678901234567890123456",  // 36 chars: maximum
            "TRANSACTION_ID; 00000000-0000-0000-0000-000000000000",  // UUID shape
            "VALUE_DATE;     2028-02-29",                            // leap day (and after booking_date)
            "VALUE_DATE;     2026-12-31",                            // after booking_date
            "AMOUNT;         0.01",
            "AMOUNT;         1",
            "AMOUNT;         1.5",
            "AMOUNT;         999999999999.99",
            "CURRENCY;       GBP",
            "CURRENCY;       USD",
            "CURRENCY;       CHF",
            "DIRECTION;      DEBIT"
    })
    void acceptsValidValues(Column column, String value) {
        assertThat(validator.validate(with(column, value))).isEmpty();
    }

    @ParameterizedTest(name = "{0} = ''{1}'' -> {2}")
    @CsvSource(delimiter = ';', value = {
            "TRANSACTION_ID; ABCDEFG;                    transaction_id: must match [A-Z0-9-]{8,36}",
            "TRANSACTION_ID; 1234567890123456789012345678901234567; transaction_id: must match [A-Z0-9-]{8,36}",
            "TRANSACTION_ID; tx-0001-ab;                 transaction_id: must match [A-Z0-9-]{8,36}",
            "TRANSACTION_ID; TX_0001_AB;                 transaction_id: must match [A-Z0-9-]{8,36}",
            "ACCOUNT_IBAN;   DE89370400440532013001;     account_iban: invalid IBAN checksum",
            "ACCOUNT_IBAN;   NOT-AN-IBAN;                account_iban: invalid IBAN format",
            "BOOKING_DATE;   2026-02-30;                 booking_date: must be a valid date (yyyy-MM-dd)",
            "BOOKING_DATE;   2027-02-29;                 booking_date: must be a valid date (yyyy-MM-dd)",
            "BOOKING_DATE;   13/12/2026;                 booking_date: must be a valid date (yyyy-MM-dd)",
            "BOOKING_DATE;   2026-12-13T10:00:00;        booking_date: must be a valid date (yyyy-MM-dd)",
            "VALUE_DATE;     2026-12-12;                 value_date: must not be before booking_date",
            "VALUE_DATE;     2026-1-13;                  value_date: must be a valid date (yyyy-MM-dd)",
            "AMOUNT;         0;                          amount: must be greater than 0",
            "AMOUNT;         0.00;                       amount: must be greater than 0",
            "AMOUNT;         -5.00;                      amount: must be a plain decimal with at most 2 fraction digits",
            "AMOUNT;         +5.00;                      amount: must be a plain decimal with at most 2 fraction digits",
            "AMOUNT;         1.001;                      amount: must be a plain decimal with at most 2 fraction digits",
            "AMOUNT;         1,000.00;                   amount: must be a plain decimal with at most 2 fraction digits",
            "AMOUNT;         1e3;                        amount: must be a plain decimal with at most 2 fraction digits",
            "AMOUNT;         .50;                        amount: must be a plain decimal with at most 2 fraction digits",
            "AMOUNT;         007.00;                     amount: must be a plain decimal with at most 2 fraction digits",
            "AMOUNT;         10.;                        amount: must be a plain decimal with at most 2 fraction digits",
            "CURRENCY;       JPY;                        currency: must be one of CHF, EUR, GBP, USD",
            "CURRENCY;       eur;                        currency: must be one of CHF, EUR, GBP, USD",
            "DIRECTION;      credit;                     direction: must be DEBIT or CREDIT",
            "DIRECTION;      C;                          direction: must be DEBIT or CREDIT"
    })
    void rejectsInvalidValues(Column column, String value, String reason) {
        assertThat(validator.validate(with(column, value))).containsExactly(reason);
    }

    @Test
    void requiredColumnsMustNotBeEmpty() {
        var row = new String[]{"", "", "", "", "", "", "", "", ""};

        assertThat(validator.validate(row)).containsExactly(
                "transaction_id: required", "account_iban: required", "booking_date: required",
                "value_date: required", "amount: required", "currency: required", "direction: required");
    }

    @Test
    void codedValuesAreNotTrimmed() {
        assertThat(validator.validate(with(Column.CURRENCY, " EUR")))
                .containsExactly("currency: leading/trailing whitespace");
        assertThat(validator.validate(with(Column.AMOUNT, "100.50\t")))
                .containsExactly("amount: leading/trailing whitespace");
    }

    @Test
    void valueDateIsNotComparedWhenBookingDateIsInvalid() {
        var row = with(Column.BOOKING_DATE, "not a date");
        row[Column.VALUE_DATE.ordinal()] = "2000-01-01";

        assertThat(validator.validate(row)).containsExactly("booking_date: must be a valid date (yyyy-MM-dd)");
    }

    @Test
    void reportsAllProblemsInColumnOrder() {
        var row = new String[]{"bad id", "DE89370400440532013001", "2026-12-13", "2026-12-12",
                "0.00", "JPY", "credit", "", ""};

        assertThat(validator.validate(row)).containsExactly(
                "transaction_id: must match [A-Z0-9-]{8,36}",
                "account_iban: invalid IBAN checksum",
                "value_date: must not be before booking_date",
                "amount: must be greater than 0",
                "currency: must be one of CHF, EUR, GBP, USD",
                "direction: must be DEBIT or CREDIT");
    }

    @Test
    void wellFormedTransactionIdHelper() {
        assertThat(RowValidator.isWellFormedTransactionId("TX-0001-AB")).isTrue();
        assertThat(RowValidator.isWellFormedTransactionId("bad id")).isFalse();
    }
}
