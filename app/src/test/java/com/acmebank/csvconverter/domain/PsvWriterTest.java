package com.acmebank.csvconverter.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.StringWriter;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class PsvWriterTest {

    static Stream<org.junit.jupiter.params.provider.Arguments> escapes() {
        return Stream.of(
                arguments("plain", "plain"),
                arguments("", ""),
                arguments("Pipe | Co", "Pipe \\| Co"),
                arguments("C:\\tmp", "C:\\\\tmp"),
                arguments("a\\|b", "a\\\\\\|b"),             // backslash then pipe: \\ then \|
                arguments("line1\nline2", "line1\\nline2"),
                arguments("line1\r\nline2", "line1\\nline2"),  // CRLF is one break
                arguments("a\rb", "a\\rb"),                     // lone CR
                arguments("end\r", "end\\r"),
                arguments("\n\n", "\\n\\n"),
                arguments("literal \\n text", "literal \\\\n text") // a typed backslash-n stays distinguishable
        );
    }

    @ParameterizedTest
    @MethodSource("escapes")
    void escapesPerFr3(String raw, String escaped) {
        assertThat(PsvWriter.escape(raw)).isEqualTo(escaped);
    }

    @Test
    void unchangedValuesAreNotCopied() {
        String value = "no special characters";
        assertThat(PsvWriter.escape(value)).isSameAs(value);
    }

    @Test
    void writesHeaderAndRowsWithLfEndings() {
        var out = new StringWriter();
        var writer = new PsvWriter(out);

        writer.writeHeader();
        writer.writeRow(new String[]{"TX-0001-AB", "DE89370400440532013000", "2026-12-13", "2026-12-13",
                "1.00", "EUR", "CREDIT", "A | B", ""});
        writer.flush();

        assertThat(out.toString()).isEqualTo("""
                transaction_id|account_iban|booking_date|value_date|amount|currency|direction|counterparty_name|reference
                TX-0001-AB|DE89370400440532013000|2026-12-13|2026-12-13|1.00|EUR|CREDIT|A \\| B|
                """);
    }
}
