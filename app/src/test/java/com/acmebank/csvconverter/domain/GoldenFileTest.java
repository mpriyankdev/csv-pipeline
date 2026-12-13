package com.acmebank.csvconverter.domain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Whole files through the converter, compared byte for byte with hand-written expectations in
 * src/test/resources/golden/<case>/:
 * <pre>
 *   input.csv               the partner file
 *   expected.psv            ledger output (absent: none expected, e.g. FAILED)
 *   expected.rejected.csv   rejected file (absent: none expected)
 *   expected-report.txt     "STATUS read=n valid=n rejected=n[ reason=...]"
 * </pre>
 * These files are marked binary in .gitattributes so git never changes their line endings.
 */
class GoldenFileTest {

    private static final Path GOLDEN = Path.of("src/test/resources/golden");

    static Stream<Path> cases() throws IOException {
        return Files.list(GOLDEN).filter(Files::isDirectory).sorted();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void convertsExactlyAsExpected(Path dir) throws IOException {
        var ledger = new ByteArrayOutputStream();
        var rejected = new ByteArrayOutputStream();

        ConversionReport report;
        try (InputStream in = Files.newInputStream(dir.resolve("input.csv"))) {
            report = new TransactionFileConverter().convert(in, ledger, rejected);
        }

        assertThat(summary(report)).isEqualTo(read(dir, "expected-report.txt").strip());
        assertThat(report.hasLedgerOutput() ? ledger.toString(StandardCharsets.UTF_8) : "")
                .isEqualTo(read(dir, "expected.psv"));
        assertThat(rejected.toString(StandardCharsets.UTF_8)).isEqualTo(read(dir, "expected.rejected.csv"));
    }

    private static String summary(ConversionReport r) {
        return r.status() + " read=" + r.rowsRead() + " valid=" + r.rowsValid() + " rejected=" + r.rowsRejected()
                + r.failureReason().map(reason -> " reason=" + reason).orElse("");
    }

    private static String read(Path dir, String name) throws IOException {
        Path file = dir.resolve(name);
        return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
    }
}
