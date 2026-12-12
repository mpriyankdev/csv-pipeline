# 0004 — Invalid rows are skipped and written to a rejected file

**Status:** Accepted

## Context
Partner files occasionally contain bad rows. Options: fail the whole file, skip bad rows, or threshold.

## Decision
Skip invalid rows. Write them unchanged to `<name>.rejected.csv` with `line_number` and `reasons`
columns. File status is `PARTIALLY_SUCCEEDED` if ≥ 1 row was rejected, `SUCCEEDED` if none.
Structural problems (unreadable file, bad header) still fail the whole file (`FAILED`).

## Consequences
- + Good rows reach the ledger without waiting for a partner fix.
- + Operations get a precise, re-submittable file of rejects.
- − Downstream must tolerate partial files; the result event tells them how many rows were dropped.
