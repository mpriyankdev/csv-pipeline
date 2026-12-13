package com.acmebank.csvconverter.pipeline;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class OutputKeysTest {

    @ParameterizedTest
    @CsvSource({
            "incoming/p1/2026-12-13/daily.csv, processed/p1/2026-12-13/daily.psv, rejected/p1/2026-12-13/daily.rejected.csv",
            "incoming/x.csv,                   processed/x.psv,                   rejected/x.rejected.csv",
            "incoming/p1/DAILY.CSV,            processed/p1/DAILY.psv,            rejected/p1/DAILY.rejected.csv",
            "incoming/p1/a.b.csv,              processed/p1/a.b.psv,              rejected/p1/a.b.rejected.csv"
    })
    void mapsIncomingCsvToOutputKeys(String input, String processed, String rejected) {
        assertThat(OutputKeys.forIncoming(input)).contains(new OutputKeys(processed, rejected));
    }

    @ParameterizedTest
    @ValueSource(strings = {"incoming/p1/daily.txt", "archive/p1/daily.csv", "incoming/.csv", "daily.csv"})
    void rejectsKeysOutsideIncomingCsv(String input) {
        assertThat(OutputKeys.forIncoming(input)).isEmpty();
    }
}
