package com.acmebank.csvconverter.domain;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;

/**
 * Writes the ledger's pipe-delimited format: a header line, then one line per valid row, columns in
 * canonical order, UTF-8 without BOM, LF line endings. Values are escaped (FR3) so that every line has
 * exactly 8 unescaped pipes and no raw line breaks.
 */
final class PsvWriter {

    private final Writer out;

    PsvWriter(Writer out) {
        this.out = out;
    }

    void writeHeader() {
        String[] names = new String[Column.values().length];
        for (Column c : Column.values()) {
            names[c.ordinal()] = c.headerName();
        }
        writeRow(names);
    }

    void writeRow(String[] canonicalValues) {
        try {
            for (int i = 0; i < canonicalValues.length; i++) {
                if (i > 0) {
                    out.write('|');
                }
                out.write(escape(canonicalValues[i]));
            }
            out.write('\n');
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * FR3: a backslash becomes two backslashes (so escapes stay unambiguous), a pipe becomes backslash-pipe,
     * a line break (CRLF or LF) becomes backslash-n, a lone CR becomes backslash-r.
     */
    static String escape(String value) {
        if (!needsEscaping(value)) {
            return value; // the common case: no copy
        }
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '|' -> sb.append("\\|");
                case '\n' -> sb.append("\\n");
                case '\r' -> {
                    if (i + 1 < value.length() && value.charAt(i + 1) == '\n') {
                        i++; // CRLF is one line break
                        sb.append("\\n");
                    } else {
                        sb.append("\\r");
                    }
                }
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean needsEscaping(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' || c == '|' || c == '\n' || c == '\r') {
                return true;
            }
        }
        return false;
    }

    void flush() {
        try {
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
