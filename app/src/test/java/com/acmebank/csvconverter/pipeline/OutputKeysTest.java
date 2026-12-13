package com.acmebank.csvconverter.pipeline;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class OutputKeysTest {

    @ParameterizedTest
    @CsvSource({
            "incoming/p1/2026-12-13/daily.csv, processed/p1/2026-12-13/daily.psv",
            "incoming/x.csv,                   processed/x.psv",
            "incoming/p1/DAILY.CSV,            processed/p1/DAILY.psv",
            "incoming/p1/a.b.csv,              processed/p1/a.b.psv"
    })
    void mapsIncomingCsvToProcessedPsv(String input, String expected) {
        assertThat(OutputKeys.processedKey(input)).contains(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"incoming/p1/daily.txt", "archive/p1/daily.csv", "incoming/.csv", "daily.csv"})
    void rejectsKeysOutsideIncomingCsv(String input) {
        assertThat(OutputKeys.processedKey(input)).isEmpty();
    }
}
