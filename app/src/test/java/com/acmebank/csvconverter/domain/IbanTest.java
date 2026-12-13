package com.acmebank.csvconverter.domain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class IbanTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "DE89370400440532013000",          // Germany (published example)
            "GB29NWBK60161331926819",          // United Kingdom
            "CH9300762011623852957",           // Switzerland
            "FR1420041010050500013M02606",     // France (letters in the BBAN)
            "NO9386011117947",                 // Norway: shortest (15)
            "MT84MALT011000012345MTLCAST001S"  // Malta: long, mixed letters
    })
    void acceptsValidIbans(String iban) {
        assertThat(Iban.problem(iban)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "DE89370400440532013001",  // last digit changed
            "DE88370400440532013000",  // check digits changed
            "GB29NWBK60161331926818"
    })
    void rejectsWrongChecksum(String iban) {
        assertThat(Iban.problem(iban)).contains("invalid IBAN checksum");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "de89370400440532013000",    // lower case: not normalised (no silent changes)
            "DE89 3704 0044 0532 0130 00", // print format with spaces
            "D189370400440532013000",    // country code must be letters
            "DEXX370400440532013000",    // check digits must be digits
            "DE8937040044",              // too short (< 15)
            "DE89370400440532013000123456789012345", // too long (> 34)
            "DE89-370400440532013000"
    })
    void rejectsWrongFormat(String iban) {
        assertThat(Iban.problem(iban)).contains("invalid IBAN format");
    }
}
