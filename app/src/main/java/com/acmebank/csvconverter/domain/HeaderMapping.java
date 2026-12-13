package com.acmebank.csvconverter.domain;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Maps the columns of the input header to {@link Column}s. Column names must match exactly, in any order.
 * A missing, unknown or duplicated column makes the whole file invalid: that is a contract problem
 * between Acme Bank and the partner, not a problem of one row.
 */
final class HeaderMapping {

    private static final char BOM = '﻿';

    private final List<String> originalHeader;
    private final int[] inputIndexByColumn = new int[Column.values().length];

    private HeaderMapping(List<String> originalHeader, Map<Column, Integer> indexes) {
        this.originalHeader = List.copyOf(originalHeader);
        indexes.forEach((column, index) -> inputIndexByColumn[column.ordinal()] = index);
    }

    static HeaderMapping parse(List<String> headerFields) {
        List<String> names = new ArrayList<>(headerFields);
        if (!names.isEmpty() && !names.getFirst().isEmpty() && names.getFirst().charAt(0) == BOM) {
            names.set(0, names.getFirst().substring(1)); // UTF-8 byte order mark (optional, see requirements)
        }

        Map<Column, Integer> indexes = new EnumMap<>(Column.class);
        var unknown = new TreeSet<String>();
        var duplicated = new TreeSet<String>();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            var column = Column.byHeaderName(name);
            if (column.isEmpty()) {
                unknown.add(name);
            } else if (indexes.putIfAbsent(column.get(), i) != null) {
                duplicated.add(name);
            }
        }
        var missing = new TreeSet<String>();
        for (Column c : Column.values()) {
            if (!indexes.containsKey(c)) {
                missing.add(c.headerName());
            }
        }

        var problems = new ArrayList<String>();
        if (!missing.isEmpty()) problems.add("missing columns " + quoted(missing));
        if (!unknown.isEmpty()) problems.add("unknown columns " + quoted(unknown));
        if (!duplicated.isEmpty()) problems.add("duplicated columns " + quoted(duplicated));
        if (!problems.isEmpty()) {
            throw new InvalidFileException("invalid header: " + String.join("; ", problems));
        }
        return new HeaderMapping(names, indexes);
    }

    private static String quoted(TreeSet<String> names) {
        return names.stream().map(n -> '"' + n + '"').collect(Collectors.joining(", "));
    }

    int fieldCount() {
        return originalHeader.size();
    }

    /** The header as the partner sent it (BOM removed), for the rejected file. */
    List<String> originalHeader() {
        return originalHeader;
    }

    /** Values of one input record in canonical {@link Column} order. */
    String[] canonicalValues(List<String> inputFields) {
        String[] values = new String[inputIndexByColumn.length];
        for (int c = 0; c < values.length; c++) {
            values[c] = inputFields.get(inputIndexByColumn[c]);
        }
        return values;
    }
}
