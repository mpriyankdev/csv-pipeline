package com.acmebank.csvconverter.pipeline;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class OutputKeysTest {

    private static IncomingFile file(String key, String uploadedAt) {
        return new IncomingFile(new JobId("in", key, "e1"), Instant.parse(uploadedAt));
    }

    @ParameterizedTest
    @CsvSource({
            "incoming/p1/2026-12-13/daily.csv, processed/p1/2026-12-13/daily.psv, rejected/p1/2026-12-13/daily.rejected.csv",
            "incoming/x.csv,                   processed/x.psv,                   rejected/x.rejected.csv",
            "incoming/p1/DAILY.CSV,            processed/p1/DAILY.psv,            rejected/p1/DAILY.rejected.csv",
            "incoming/p1/a.b.csv,              processed/p1/a.b.psv,              rejected/p1/a.b.rejected.csv"
    })
    void outputsKeepThePlainName(String input, String processed, String rejected) {
        var keys = OutputKeys.forIncoming(file(input, "2026-12-13T10:00:00Z")).orElseThrow();

        assertThat(keys.processed()).isEqualTo(processed);
        assertThat(keys.rejected()).isEqualTo(rejected);
    }

    @Test
    void auditCopiesAreUniquePerUploadDateAndContent() {
        var keys = OutputKeys.forIncoming(file("incoming/p1/DAILY.CSV", "2026-12-13T23:59:59Z")).orElseThrow();

        assertThat(keys.archived()).isEqualTo("archive/2026-12-13/e1/p1/DAILY.CSV");
        assertThat(keys.failed()).isEqualTo("failed/2026-12-13/e1/p1/DAILY.CSV");
        assertThat(keys.error()).isEqualTo("failed/2026-12-13/e1/p1/DAILY.error.json");
    }

    @Test
    void dateIsTakenInUtc() {
        var keys = OutputKeys.forIncoming(file("incoming/x.csv", "2026-12-14T00:30:00Z")).orElseThrow();

        assertThat(keys.archived()).startsWith("archive/2026-12-14/");
    }

    @ParameterizedTest
    @ValueSource(strings = {"incoming/p1/daily.txt", "archive/p1/daily.csv", "incoming/.csv", "daily.csv"})
    void rejectsKeysOutsideIncomingCsv(String input) {
        assertThat(OutputKeys.forIncoming(file(input, "2026-12-13T10:00:00Z"))).isEmpty();
    }
}
