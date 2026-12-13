package com.acmebank.csvconverter.domain;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HeaderMappingTest {

    static final List<String> CANONICAL = Arrays.stream(Column.values()).map(Column::headerName).toList();

    @Test
    void acceptsCanonicalHeader() {
        var mapping = HeaderMapping.parse(CANONICAL);

        assertThat(mapping.fieldCount()).isEqualTo(9);
        assertThat(mapping.canonicalValues(List.of("a", "b", "c", "d", "e", "f", "g", "h", "i")))
                .containsExactly("a", "b", "c", "d", "e", "f", "g", "h", "i");
    }

    @Test
    void acceptsAnyOrderAndMapsToCanonicalOrder() {
        var reversed = new ArrayList<>(CANONICAL);
        Collections.reverse(reversed);

        var mapping = HeaderMapping.parse(reversed);

        assertThat(mapping.canonicalValues(List.of("i", "h", "g", "f", "e", "d", "c", "b", "a")))
                .containsExactly("a", "b", "c", "d", "e", "f", "g", "h", "i");
        assertThat(mapping.originalHeader()).isEqualTo(reversed);
    }

    @Test
    void stripsUtf8ByteOrderMark() {
        var withBom = new ArrayList<>(CANONICAL);
        withBom.set(0, "﻿" + withBom.getFirst());

        assertThat(HeaderMapping.parse(withBom).originalHeader()).isEqualTo(CANONICAL);
    }

    @Test
    void rejectsMissingColumns() {
        var header = CANONICAL.subList(0, 7);

        assertThatThrownBy(() -> HeaderMapping.parse(header))
                .isInstanceOf(InvalidFileException.class)
                .hasMessage("invalid header: missing columns \"counterparty_name\", \"reference\"");
    }

    @Test
    void rejectsUnknownAndDuplicatedColumnsAndIsCaseSensitive() {
        var header = new ArrayList<>(CANONICAL);
        header.set(5, "Currency");     // wrong case: unknown, and currency now missing
        header.add("transaction_id");  // duplicate
        header.add("extra");

        assertThatThrownBy(() -> HeaderMapping.parse(header))
                .isInstanceOf(InvalidFileException.class)
                .hasMessage("invalid header: missing columns \"currency\"; unknown columns \"Currency\", \"extra\"; "
                        + "duplicated columns \"transaction_id\"");
    }

    @Test
    void rejectsEmptyHeaderField() {
        assertThatThrownBy(() -> HeaderMapping.parse(List.of("")))
                .hasMessageContaining("unknown columns \"\"");
    }
}
