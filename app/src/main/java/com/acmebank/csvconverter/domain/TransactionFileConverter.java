package com.acmebank.csvconverter.domain;

import de.siegmar.fastcsv.reader.CsvParseException;
import de.siegmar.fastcsv.reader.CsvReader;
import de.siegmar.fastcsv.reader.CsvRecord;
import de.siegmar.fastcsv.reader.FieldMismatchStrategy;

import java.io.BufferedWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

/**
 * Converts one partner transaction file (RFC 4180 CSV, UTF-8, optional BOM) into the ledger's
 * pipe-delimited file plus a rejected-rows file. Streams row by row: memory does not grow with the file,
 * apart from the duplicate detector (see {@link DuplicateIdDetector}).
 *
 * <p>Outcomes (requirements FR2, FR4, FR7; ADR 0004, 0009):
 * <ul>
 *   <li>SUCCEEDED: every row valid.</li>
 *   <li>PARTIALLY_SUCCEEDED: some rows rejected, at least one valid.</li>
 *   <li>FAILED: empty file, invalid header, no data rows, no valid rows, not UTF-8, malformed CSV
 *       (e.g. an unclosed quote). The ledger output must then be discarded by the caller.</li>
 * </ul>
 * I/O failures of the streams themselves are NOT outcomes: they propagate, so the message is retried.
 *
 * <p>Pure Java + FastCSV: no Spring, no AWS (enforced by an ArchUnit test).
 */
public final class TransactionFileConverter {

    /**
     * @param input    the partner file; not closed
     * @param ledger   receives the .psv; flushed, not closed
     * @param rejected receives the .rejected.csv (nothing is written when no row is rejected); flushed, not closed
     */
    public ConversionReport convert(InputStream input, OutputStream ledger, OutputStream rejected) {
        var psv = new PsvWriter(new BufferedWriter(new OutputStreamWriter(ledger, StandardCharsets.UTF_8)));
        var rejectedWriter = (RejectedCsvWriter) null;
        long rowsRead = 0;
        long rowsValid = 0;
        long rowsRejected = 0;

        // Not closed on purpose: closing the CsvReader would close the caller's stream, and it holds nothing else.
        CsvReader<CsvRecord> csv = CsvReader.builder()
                // A wrong field count is a ROW problem: keep the record (IGNORE) and reject it ourselves.
                // Never SKIP: the row would disappear without a trace.
                .extraFieldStrategy(FieldMismatchStrategy.IGNORE)
                .missingFieldStrategy(FieldMismatchStrategy.IGNORE)
                // An unclosed quote swallows the rest of the file: a structural error (FR7). Explicit, not a default.
                .allowUnclosedQuote(false)
                .ofCsvRecord(strictUtf8(input));
        try {
            Iterator<CsvRecord> records = csv.iterator();
            if (!records.hasNext()) {
                return ConversionReport.failed("file is empty", 0, 0, 0);
            }
            var header = HeaderMapping.parse(records.next().getFields());
            rejectedWriter = new RejectedCsvWriter(
                    new BufferedWriter(new OutputStreamWriter(rejected, StandardCharsets.UTF_8)),
                    header.originalHeader());
            psv.writeHeader();

            var validator = new RowValidator();
            var ids = new DuplicateIdDetector();
            while (records.hasNext()) {
                CsvRecord record = records.next();
                rowsRead++;
                List<String> reasons = reasonsFor(record, header, validator, ids);
                if (reasons.isEmpty()) {
                    psv.writeRow(header.canonicalValues(record.getFields()));
                    rowsValid++;
                } else {
                    rejectedWriter.write(record.getStartingLineNumber(), reasons, record.getFields());
                    rowsRejected++;
                }
            }
        } catch (InvalidFileException e) {
            return ConversionReport.failed(e.getMessage(), rowsRead, rowsValid, rowsRejected);
        } catch (CsvParseException e) {
            return ConversionReport.failed("malformed CSV: " + e.getMessage(), rowsRead, rowsValid, rowsRejected);
        } catch (RuntimeException e) {
            if (causedBy(e, CharacterCodingException.class)) {
                return ConversionReport.failed("not valid UTF-8 (after " + rowsRead + " data rows)",
                        rowsRead, rowsValid, rowsRejected);
            }
            throw e; // a real I/O problem (e.g. S3 connection): let the caller retry
        } finally {
            psv.flush();
            if (rejectedWriter != null) {
                rejectedWriter.flush();
            }
        }

        if (rowsRead == 0) {
            return ConversionReport.failed("no data rows", 0, 0, 0);
        }
        if (rowsValid == 0) {
            return ConversionReport.failed("no valid rows", rowsRead, 0, rowsRejected);
        }
        var status = rowsRejected == 0 ? ConversionStatus.SUCCEEDED : ConversionStatus.PARTIALLY_SUCCEEDED;
        return new ConversionReport(status, rowsRead, rowsValid, rowsRejected, Optional.empty());
    }

    private static List<String> reasonsFor(CsvRecord record, HeaderMapping header, RowValidator validator,
                                           DuplicateIdDetector ids) {
        if (record.getFieldCount() != header.fieldCount()) {
            return List.of("expected " + header.fieldCount() + " fields, found " + record.getFieldCount());
        }
        String[] values = header.canonicalValues(record.getFields());
        List<String> reasons = validator.validate(values);

        // First occurrence wins, whatever else is wrong with that row: the partner will resubmit it with the
        // same id, so a later row with that id would clash then too. Malformed ids are not tracked.
        String id = values[Column.TRANSACTION_ID.ordinal()];
        if (RowValidator.isWellFormedTransactionId(id) && !ids.firstOccurrence(id)) {
            reasons = new ArrayList<>(reasons);
            reasons.addFirst(Column.TRANSACTION_ID.headerName() + ": duplicate in file"); // first column first
        }
        return reasons;
    }

    /** Java's default decoder silently replaces invalid bytes with U+FFFD; for bank data we want an error. */
    private static Reader strictUtf8(InputStream input) {
        return new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT));
    }

    private static boolean causedBy(Throwable e, Class<? extends Throwable> type) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }
}
