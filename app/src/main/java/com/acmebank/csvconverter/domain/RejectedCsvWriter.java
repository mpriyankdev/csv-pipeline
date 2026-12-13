package com.acmebank.csvconverter.domain;

import de.siegmar.fastcsv.writer.CsvWriter;
import de.siegmar.fastcsv.writer.LineDelimiter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;

/**
 * FR4 rejected file: {@code line_number,reasons,<the partner's original columns>}. The two extra columns
 * come FIRST, so they line up even for a row with too few or too many fields. Field values are the ones
 * the partner sent, re-quoted per RFC 4180 where needed. The header is written lazily with the first
 * rejected row, so a file without rejects produces no output at all.
 */
final class RejectedCsvWriter {

    private final CsvWriter csv;
    private final List<String> originalHeader;
    private boolean headerWritten;

    RejectedCsvWriter(Writer out, List<String> originalHeader) {
        // no close() on this writer: it would close the caller's stream; flush() is enough
        this.csv = CsvWriter.builder().lineDelimiter(LineDelimiter.LF).build(out);
        this.originalHeader = originalHeader;
    }

    void write(long lineNumber, List<String> reasons, List<String> originalFields) {
        if (!headerWritten) {
            csv.writeRecord(prefixed("line_number", "reasons", originalHeader));
            headerWritten = true;
        }
        csv.writeRecord(prefixed(Long.toString(lineNumber), String.join("; ", reasons), originalFields));
    }

    private static List<String> prefixed(String first, String second, List<String> rest) {
        var record = new ArrayList<String>(rest.size() + 2);
        record.add(first);
        record.add(second);
        record.addAll(rest);
        return record;
    }

    void flush() {
        try {
            csv.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
