# 0009 — CSV parsing, validation rules and output formats

**Status:** Accepted (Phase 3, 2026-12-13)

## Context
`docs/requirements.md` defines the columns and rules, but leaves open how CSV is parsed, how memory stays
flat for 1 GB files (NFR1), and several format details. The business rules below (B1–B6) were confirmed
with the product owner on 2026-12-13.

## Decisions

### Parsing
- **FastCSV 4.4** (`de.siegmar:fastcsv`), a streaming RFC 4180 parser and writer with no dependencies.
  *Why:* quoted fields can contain commas, quotes and newlines, which makes a hand-written parser a likely
  source of bugs. FastCSV reports each record's **starting line number** (needed for FR4). Commons CSV only
  knows the line it has reached *after* parsing a record, which is wrong for records that span lines.
- Settings are explicit, not left to defaults (in 4.4 an unclosed quote is accepted by default):
  `extraFieldStrategy` and `missingFieldStrategy` are `IGNORE`, so a wrong field count becomes a *row*
  rejection. `SKIP` would make rows disappear without a trace. `allowUnclosedQuote` is `false`, so the file
  FAILS: an unclosed quote swallows the rest of the file.
- **Strict UTF-8 decoding** (`CodingErrorAction.REPORT`). Java's default replaces invalid bytes with U+FFFD,
  which would silently corrupt names and references. Invalid bytes make the file FAILED instead.
- An optional UTF-8 BOM is removed. Blank lines are skipped. Line numbers are physical lines, the header
  is line 1, and a record's number is the line it starts on.

### Business rules
| # | Rule |
|---|---|
| B1 | The `.psv` starts with a header row (column names in canonical order). |
| B2 | Header: all 9 columns, exact (case-sensitive) names, **any order**. A missing, unknown or duplicated column FAILS the file. Output always uses the canonical order. |
| B3 | A file in which every row is invalid is **FAILED** ("no valid rows"); the rejected file is still written. |
| B4 | A header with no data rows is **FAILED** ("no data rows"); an empty file is FAILED ("file is empty"). |
| B5 | Coded values are **never trimmed or normalised**: `" EUR"` gives "leading/trailing whitespace", lower-case or spaced IBANs are invalid. The free-text columns (`counterparty_name`, `reference`) are kept exactly as sent. |
| B6 | Rejected file: `line_number,reasons` come **first**, then the partner's original columns re-quoted per RFC 4180. They then line up even for rows with the wrong field count. |

### Validation details
- **All** problems of a row are reported, in column order, as `<column>: <problem>`, joined by `; `.
- `amount` is a plain decimal: no sign, exponent or thousands separator, no leading zeros, at most 2 fraction
  digits, greater than 0. It is copied unchanged (no re-formatting).
- Dates use `uuuu-MM-dd` with `ResolverStyle.STRICT`, so 2026-02-30 is rejected rather than quietly turned
  into 2026-02-28. `value_date` is only compared with `booking_date` when the latter is itself valid.
- IBAN: electronic format (`[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}`) plus the ISO 13616 mod-97 checksum, computed
  digit by digit (no `BigInteger` per row). Country-specific lengths are not checked.
- A wrong field count gives only "expected N fields, found M": the other fields cannot be trusted.

### Duplicate transaction_id in constant memory per id
- The **first occurrence wins**, whatever else is wrong with that row: the partner will resubmit it with the
  same id. Malformed ids are not tracked.
- Only a **64-bit hash** of each id is kept, in an open-addressing `long` table at most half full
  (16–32 bytes per id). 7 million rows (about 1 GB) need about 128 MiB, against about 600 MB for a
  `HashSet<String>`.
- The collision probability is about n²/2⁶⁵ (roughly 1 in a million at 7 million ids). A collision rejects a
  valid row as a duplicate, which is the safe direction: nothing wrong reaches the ledger, and the row is in
  the rejected file with its reason.

### Output formats
- `.psv`: UTF-8 without BOM, LF line endings, `|` separator. FR3 escaping: `\` becomes `\\` (applied first,
  so escapes stay unambiguous), `|` becomes `\|`, CRLF or LF becomes `\n`, and a lone CR becomes `\r`.
- `.rejected.csv`: UTF-8, LF line endings, RFC 4180 quoting (only where needed). It is written only when at
  least one row is rejected.

### Outcome vs. error
A FAILED file is a **business outcome**: it is logged, and the SQS message is consumed, because retrying the
same bytes cannot help. I/O errors (S3 unavailable, ...) are **errors**: they propagate, so the message is
retried and ends up in the DLQ. Phase 4 moves FAILED sources to `failed/` with an `.error.json` (FR7).

### Architecture
`com.acmebank.csvconverter.domain` depends only on the JDK and FastCSV. An ArchUnit test fails the build
otherwise. JaCoCo fails the build if domain line or branch coverage drops below 90 %.

## Consequences
- \+ The rules are specified twice: by table-driven unit tests and by golden files
  (`app/src/test/resources/golden/<case>/`). The deployed smoke test checks the golden `mixed` case
  byte for byte.
- \+ Memory is flat apart from the duplicate table.
- − Phase 3 writes the outputs to `/tmp` before uploading. Lambda's default 512 MB of ephemeral storage limits
  the output size until Phase 4 streams multipart uploads.
- − Golden files must keep their exact bytes; `.gitattributes` marks them `-text`.
