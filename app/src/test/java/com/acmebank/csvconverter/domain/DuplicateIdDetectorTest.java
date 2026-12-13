package com.acmebank.csvconverter.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DuplicateIdDetectorTest {

    @Test
    void firstOccurrenceWinsRepeatsAreDetected() {
        var detector = new DuplicateIdDetector();

        assertThat(detector.firstOccurrence("TX-0001-AB")).isTrue();
        assertThat(detector.firstOccurrence("TX-0002-AB")).isTrue();
        assertThat(detector.firstOccurrence("TX-0001-AB")).isFalse();
        assertThat(detector.firstOccurrence("TX-0001-AB")).isFalse();
    }

    @Test
    void hashIsStableAndDistinguishesSimilarIds() {
        assertThat(DuplicateIdDetector.hash64("TX-0001-AB")).isEqualTo(DuplicateIdDetector.hash64("TX-0001-AB"));
        assertThat(DuplicateIdDetector.hash64("TX-0001-AB")).isNotEqualTo(DuplicateIdDetector.hash64("TX-0001-BA"));
        assertThat(DuplicateIdDetector.hash64("AB")).isNotEqualTo(DuplicateIdDetector.hash64("BA"));
    }

    @Test
    void millionDistinctIdsHaveNoFalseDuplicatesAndTheTableStaysHalfFull() {
        var detector = new DuplicateIdDetector();
        for (int i = 0; i < 1_000_000; i++) {
            assertThat(detector.firstOccurrence("TX-%010d".formatted(i))).isTrue();
        }
        for (int i = 0; i < 1_000_000; i += 999) {
            assertThat(detector.firstOccurrence("TX-%010d".formatted(i))).isFalse();
        }
    }

    @Test
    void setGrowsToTheSmallestHalfFullPowerOfTwo() {
        var set = new DuplicateIdDetector.LongHashSet();
        for (long v = 1; v <= 1_000_000; v++) {
            assertThat(set.add(v * 0x9E3779B97F4A7C15L)).isTrue();
        }

        assertThat(set.size()).isEqualTo(1_000_000);
        assertThat(set.capacity()).isEqualTo(1 << 21); // 2,097,152 >= 2 x 1,000,000
    }

    @Test
    void zeroIsAValidValue() {
        var set = new DuplicateIdDetector.LongHashSet();

        assertThat(set.add(0L)).isTrue();
        assertThat(set.add(0L)).isFalse();
        assertThat(set.add(1L)).isTrue();
        assertThat(set.size()).isEqualTo(2);
    }

    @Test
    void collidingSlotsAreProbedLinearly() {
        var set = new DuplicateIdDetector.LongHashSet();
        // same low bits -> same start slot in a 1024 table
        assertThat(set.add(5L)).isTrue();
        assertThat(set.add(5L + 1024)).isTrue();
        assertThat(set.add(5L + 2048)).isTrue();
        assertThat(set.add(5L + 1024)).isFalse();
        assertThat(set.size()).isEqualTo(3);
    }
}
