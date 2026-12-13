package com.acmebank.csvconverter.domain;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransactionFileConverterTest {

    static final String HEADER =
            "transaction_id,account_iban,booking_date,value_date,amount,currency,direction,counterparty_name,reference\n";
    static final String VALID_ROW = "TX-0001-AB,DE89370400440532013000,2026-12-13,2026-12-13,100.50,EUR,CREDIT,Acme,INV-1\n";
    static final String PSV_HEADER =
            "transaction_id|account_iban|booking_date|value_date|amount|currency|direction|counterparty_name|reference\n";

    record Result(ConversionReport report, String psv, String rejected) {
    }

    static Result convert(byte[] input) {
        var ledger = new ByteArrayOutputStream();
        var rejected = new ByteArrayOutputStream();
        var report = new TransactionFileConverter().convert(new ByteArrayInputStream(input), ledger, rejected);
        return new Result(report, ledger.toString(StandardCharsets.UTF_8), rejected.toString(StandardCharsets.UTF_8));
    }

    static Result convert(String input) {
        return convert(input.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void allValidRowsSucceed() {
        var result = convert(HEADER + VALID_ROW);

        assertThat(result.report()).isEqualTo(new ConversionReport(ConversionStatus.SUCCEEDED, 1, 1, 0, Optional.empty()));
        assertThat(result.psv()).isEqualTo(PSV_HEADER
                + "TX-0001-AB|DE89370400440532013000|2026-12-13|2026-12-13|100.50|EUR|CREDIT|Acme|INV-1\n");
        assertThat(result.rejected()).isEmpty(); // no rejects: no rejected file at all
        assertThat(result.report().hasLedgerOutput()).isTrue();
        assertThat(result.report().hasRejectedOutput()).isFalse();
    }

    @Test
    void handlesBomAndCrlfLineEndings() {
        var input = "﻿" + (HEADER + VALID_ROW).replace("\n", "\r\n");

        var result = convert(input);

        assertThat(result.report().status()).isEqualTo(ConversionStatus.SUCCEEDED);
        assertThat(result.psv()).startsWith(PSV_HEADER).doesNotContain("\r").doesNotContain("﻿");
    }

    @Test
    void blankLinesAreSkipped() {
        var result = convert(HEADER + "\n" + VALID_ROW + "\n\n");

        assertThat(result.report().rowsRead()).isEqualTo(1);
        assertThat(result.report().status()).isEqualTo(ConversionStatus.SUCCEEDED);
    }

    @Test
    void lineNumbersAreThoseOfTheRecordStartAcrossMultiLineFields() {
        var input = HEADER
                + "TX-0001-AB,DE89370400440532013000,2026-12-13,2026-12-13,1.00,EUR,CREDIT,\"two\nlines\",\n" // 2-3
                + "TX-0002-AB,DE89370400440532013000,2026-12-13,2026-12-13,1.00,EUR,WRONG,,\n";              // 4

        var result = convert(input);

        assertThat(result.rejected()).isEqualTo("""
                line_number,reasons,transaction_id,account_iban,booking_date,value_date,amount,currency,direction,counterparty_name,reference
                4,direction: must be DEBIT or CREDIT,TX-0002-AB,DE89370400440532013000,2026-12-13,2026-12-13,1.00,EUR,WRONG,,
                """);
    }

    @Test
    void duplicateIsReportedFirstAmongReasons() {
        var input = HEADER + VALID_ROW
                + "TX-0001-AB,DE89370400440532013000,2026-12-13,2026-12-13,1.00,JPY,CREDIT,,\n";

        var result = convert(input);

        // the reasons contain commas, so RFC 4180 quotes that field
        assertThat(result.rejected())
                .contains("\n3,\"transaction_id: duplicate in file; currency: must be one of CHF, EUR, GBP, USD\",TX-0001-AB,");
        assertThat(result.report().status()).isEqualTo(ConversionStatus.PARTIALLY_SUCCEEDED);
    }

    @Test
    void emptyFileFails() {
        var result = convert("");

        assertThat(result.report()).isEqualTo(ConversionReport.failed("file is empty", 0, 0, 0));
        assertThat(result.report().hasLedgerOutput()).isFalse();
    }

    @Test
    void headerOnlyFails() {
        assertThat(convert(HEADER).report()).isEqualTo(ConversionReport.failed("no data rows", 0, 0, 0));
    }

    @Test
    void invalidHeaderFails() {
        var result = convert("id,iban\n" + VALID_ROW);

        assertThat(result.report().status()).isEqualTo(ConversionStatus.FAILED);
        assertThat(result.report().failureReason()).get().asString().startsWith("invalid header: missing columns");
    }

    @Test
    void noValidRowsFailsButStillReportsTheRejects() {
        var result = convert(HEADER + "TX-0001-AB,bad,2026-12-13,2026-12-13,1.00,EUR,CREDIT,,\n");

        assertThat(result.report()).isEqualTo(ConversionReport.failed("no valid rows", 1, 0, 1));
        assertThat(result.report().hasRejectedOutput()).isTrue();
        assertThat(result.rejected()).contains("2,account_iban: invalid IBAN format");
    }

    @Test
    void unclosedQuoteFailsTheFile() {
        var result = convert(HEADER + VALID_ROW + "TX-0002-AB,\"never closed,x\n");

        assertThat(result.report().status()).isEqualTo(ConversionStatus.FAILED);
        assertThat(result.report().failureReason()).get().asString().startsWith("malformed CSV");
    }

    @Test
    void invalidUtf8FailsTheFileInsteadOfCorruptingData() {
        byte[] head = (HEADER + VALID_ROW).getBytes(StandardCharsets.UTF_8);
        byte[] bad = "TX-0002-AB,DE89370400440532013000,2026-12-13,2026-12-13,1.00,EUR,CREDIT,Müller,\n"
                .getBytes(StandardCharsets.ISO_8859_1); // 'ü' as a single Latin-1 byte: invalid in UTF-8
        byte[] input = new byte[head.length + bad.length];
        System.arraycopy(head, 0, input, 0, head.length);
        System.arraycopy(bad, 0, input, head.length, bad.length);

        var result = convert(input);

        assertThat(result.report().status()).isEqualTo(ConversionStatus.FAILED);
        assertThat(result.report().failureReason()).get().asString().startsWith("not valid UTF-8");
    }

    @Test
    void ioErrorsPropagateSoTheMessageIsRetried() {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("connection reset");
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                throw new IOException("connection reset");
            }
        };

        assertThatThrownBy(() -> new TransactionFileConverter()
                .convert(broken, new ByteArrayOutputStream(), new ByteArrayOutputStream()))
                .isInstanceOf(UncheckedIOException.class)
                .hasRootCauseMessage("connection reset");
    }

    @Test
    void doesNotCloseTheCallersStreams() {
        var closed = new AtomicBoolean();
        var input = new FilterInputStream(new ByteArrayInputStream((HEADER + VALID_ROW).getBytes(StandardCharsets.UTF_8))) {
            @Override
            public void close() {
                closed.set(true);
            }
        };

        new TransactionFileConverter().convert(input, new ByteArrayOutputStream(), new ByteArrayOutputStream());

        assertThat(closed).isFalse();
    }
}
