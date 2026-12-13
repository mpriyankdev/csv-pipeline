package com.acmebank.csvconverter.domain;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * IBAN validation (ISO 13616): electronic format, then the mod-97 checksum.
 * No normalisation: lower case or the spaced print format is reported, not silently fixed.
 * Country-specific lengths are not checked; the checksum catches almost every typo.
 */
final class Iban {

    // 2-letter country, 2 check digits, 11..30 alphanumerics: total length 15..34
    private static final Pattern FORMAT = Pattern.compile("[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}");

    private Iban() {
    }

    static Optional<String> problem(String iban) {
        if (!FORMAT.matcher(iban).matches()) {
            return Optional.of("invalid IBAN format");
        }
        return mod97(iban) == 1 ? Optional.empty() : Optional.of("invalid IBAN checksum");
    }

    /** Remainder of the rearranged IBAN (first 4 chars moved to the end, A=10..Z=35) modulo 97. */
    private static int mod97(String iban) {
        String rearranged = iban.substring(4) + iban.substring(0, 4);
        int remainder = 0;
        for (int i = 0; i < rearranged.length(); i++) {
            int value = Character.digit(rearranged.charAt(i), 36); // '0'..'9' -> 0..9, 'A'..'Z' -> 10..35
            remainder = value < 10
                    ? (remainder * 10 + value) % 97
                    : (remainder * 100 + value) % 97;
        }
        return remainder;
    }
}
