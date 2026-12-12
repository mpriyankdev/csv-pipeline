# Requirements — Acme Bank Transaction File Converter

> Acme Bank is a **fictional** organisation used to give the project realistic rules.

## Business context
Acme Bank's partner payment processors drop a **daily transactions file (CSV)** into an
inbound S3 location. The bank's legacy core-banking ledger can only ingest
**pipe-delimited (`|`) files**. Today an operator converts these by hand; we automate it.

## Input file
`s3://<env>-acme-txn-inbound/incoming/<partner>/<yyyy-mm-dd>/<name>.csv` — UTF-8 (optional BOM),
RFC 4180 CSV, first line is a header.

| Column | Rule |
|---|---|
| `transaction_id` | required, unique within the file, `[A-Z0-9-]{8,36}` |
| `account_iban` | required, valid IBAN (ISO 13616 mod-97 checksum) |
| `booking_date` | required, ISO `yyyy-MM-dd` |
| `value_date` | required, ISO `yyyy-MM-dd`, not before `booking_date` |
| `amount` | required, decimal > 0, max 2 fraction digits |
| `currency` | required, one of the supported ISO 4217 codes (EUR, GBP, USD, CHF) |
| `direction` | `DEBIT` or `CREDIT` |
| `counterparty_name` | optional, free text (may contain commas, quotes, pipes, newlines) |
| `reference` | optional, free text |

## Functional requirements
- **FR1** A new `.csv` under `incoming/` triggers processing automatically.
- **FR2** Valid rows are written, in input order, to
  `s3://<env>-acme-txn-outbound/processed/<same path>/<name>.psv` with `|` as separator.
- **FR3** A literal `|` inside a value is escaped as `\|`; a literal `\` as `\\`; embedded newlines as `\n`.
- **FR4** Invalid rows are **skipped** and written, unchanged, to
  `.../rejected/<same path>/<name>.rejected.csv` with two extra columns: `line_number`, `reasons`.
- **FR5** Every file produces a **job record** (DynamoDB) with status
  `SUCCEEDED | PARTIALLY_SUCCEEDED | FAILED`, row counts, timings, output locations.
- **FR6** Every file produces a **result event** on SNS (`file-processing-results`).
- **FR7** A file that cannot be processed at all (unreadable, missing/invalid header, empty)
  is moved to `failed/` with an `<name>.error.json` next to it, status `FAILED`.
- **FR8** The same file (same key + ETag) delivered twice is processed **once** (idempotency).
- **FR9** The source file is moved to `archive/` after successful processing.

## Non-functional requirements
| Id | Requirement |
|---|---|
| NFR1 | Files up to **1 GB** processed within the 15-minute Lambda limit; memory flat (streaming). |
| NFR2 | At-least-once delivery tolerated; no duplicate outputs (FR8). |
| NFR3 | Transient failures retried 3× then land in a DLQ; DLQ can be replayed. |
| NFR4 | Structured JSON logs with `jobId` correlation; metrics `RowsProcessed`, `RowsRejected`, `DurationMs`. |
| NFR5 | Infrastructure 100 % OpenTofu; no manual console changes. |
| NFR6 | Every deployed version is traceable to a git commit and CI build. |
| NFR7 | Same code and modules run on Floci (local) and real AWS; only env config differs. |
| NFR8 | Least-privilege IAM for the Lambda. |
