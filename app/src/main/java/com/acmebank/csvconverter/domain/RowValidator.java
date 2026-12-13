package com.acmebank.csvconverter.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static com.acmebank.csvconverter.domain.Column.BOOKING_DATE;

/**
 * The field rules of docs/requirements.md for one row. Returns every problem, in column order, as
 * {@code "<column>: <problem>"} so a partner can fix a row in one go. Uniqueness of transaction_id needs
 * state across rows and lives in {@link DuplicateIdDetector}.
 */
final class RowValidator {

    private static final Pattern TRANSACTION_ID_FORMAT = Pattern.compile("[A-Z0-9-]{8,36}");
    // plain decimal: no sign, no exponent, no thousands separator, no leading zeros, at most 2 fraction digits
    private static final Pattern AMOUNT_FORMAT = Pattern.compile("(0|[1-9][0-9]*)(\\.[0-9]{1,2})?");
    // uuuu (not yyyy) + STRICT: rejects 2026-02-30 instead of quietly turning it into 2026-02-28
    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
    static final Set<String> CURRENCIES = Set.of("CHF", "EUR", "GBP", "USD");
    private static final Set<String> DIRECTIONS = Set.of("DEBIT", "CREDIT");

    /** @param values one row in canonical {@link Column} order */
    List<String> validate(String[] values) {
        var reasons = new ArrayList<String>();

        for (Column column : Column.values()) {
            String value = values[column.ordinal()];
            if (!column.required()) {
                continue; // free text: anything goes, kept exactly as sent
            }
            if (value.isEmpty()) {
                reasons.add(column.headerName() + ": required");
            } else if (!value.equals(value.strip())) {
                reasons.add(column.headerName() + ": leading/trailing whitespace");
            } else {
                problem(column, value, values).ifPresent(p -> reasons.add(column.headerName() + ": " + p));
            }
        }
        return reasons;
    }

    private Optional<String> problem(Column column, String value, String[] row) {
        return switch (column) {
            case TRANSACTION_ID -> TRANSACTION_ID_FORMAT.matcher(value).matches()
                    ? Optional.empty() : Optional.of("must match [A-Z0-9-]{8,36}");
            case ACCOUNT_IBAN -> Iban.problem(value);
            case BOOKING_DATE -> date(value).isPresent()
                    ? Optional.empty() : Optional.of("must be a valid date (yyyy-MM-dd)");
            case VALUE_DATE -> valueDateProblem(value, row[BOOKING_DATE.ordinal()]);
            case AMOUNT -> amountProblem(value);
            case CURRENCY -> CURRENCIES.contains(value)
                    ? Optional.empty() : Optional.of("must be one of CHF, EUR, GBP, USD");
            case DIRECTION -> DIRECTIONS.contains(value)
                    ? Optional.empty() : Optional.of("must be DEBIT or CREDIT");
            case COUNTERPARTY_NAME, REFERENCE -> Optional.empty();
        };
    }

    private static Optional<String> valueDateProblem(String value, String bookingDate) {
        var valueDate = date(value);
        if (valueDate.isEmpty()) {
            return Optional.of("must be a valid date (yyyy-MM-dd)");
        }
        // only comparable when booking_date itself is valid; otherwise booking_date already has a reason
        var booking = date(bookingDate);
        return booking.isPresent() && valueDate.get().isBefore(booking.get())
                ? Optional.of("must not be before booking_date") : Optional.empty();
    }

    private static Optional<String> amountProblem(String value) {
        if (!AMOUNT_FORMAT.matcher(value).matches()) {
            return Optional.of("must be a plain decimal with at most 2 fraction digits");
        }
        return new BigDecimal(value).signum() > 0 ? Optional.empty() : Optional.of("must be greater than 0");
    }

    private static Optional<LocalDate> date(String value) {
        try {
            return Optional.of(LocalDate.parse(value, ISO_DATE));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /** Used by the converter: the id is only tracked for duplicates when it is well-formed. */
    static boolean isWellFormedTransactionId(String value) {
        return TRANSACTION_ID_FORMAT.matcher(value).matches();
    }
}
