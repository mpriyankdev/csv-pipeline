# 0011 — Streaming outputs with S3 multipart upload

**Status:** Accepted (Phase 4, 2026-12-13)

## Context
NFR1 requires files up to 1 GB with flat memory. Phase 3 wrote the outputs to `/tmp` (512 MB by default)
and uploaded them afterwards, because PutObject needs the size up front. The output size is unknown while
streaming.

## Decision
- **`S3MultipartOutputStream`** (about 200 lines, on the existing synchronous `S3Client`): bytes fill an
  8 MiB buffer, and each full buffer is uploaded as a part *while converting*. Memory is one buffer per output,
  whatever the file size. An output smaller than one part is sent with a single PutObject.
- **All or nothing:** nothing is visible until `commit()`. `abort()`, or closing the upload without a
  commit, discards it. That is how a FAILED file's half-written ledger never appears. Closing the *stream*
  (as Jackson and Writers do) is not an abort.
- Each part carries a CRC32 checksum, which S3 verifies.
- **Lifecycle rule** on both buckets: abort incomplete multipart uploads after 1 day. Uploads left by a killed
  invocation (ours) or by partners are invisible but billed.
- IAM: `s3:PutObject` covers create, upload-part and complete; `s3:AbortMultipartUpload` is granted separately.

## Alternatives rejected
- **Transfer Manager (CRT-based S3 client):** a large native dependency, more cold-start time and an async
  API, for a feature we need about 200 lines of.
- **More `/tmp` (up to 10 GB ephemeral storage):** works, but costs disk I/O, needs cleanup, and the input would
  still be read twice.

## Consequences
- \+ Verified on Floci: a 200 MB file (1.88 million rows) took 5.5 s with the default 512 MB `/tmp` and no disk use.
  The function container used 322 MiB of 1 GiB. Phase 9 measures 1 GB.
- \+ A 13 MB multipart ledger is checked byte for byte in an integration test.
- − S3 limits: at most 10,000 parts, so 8 MiB parts allow about 80 GB per object (far above our 1 GB). Every
  part except the last must be at least 5 MiB, which the class enforces.
- To verify on real AWS (Phase 10): the ETag preconditions (`If-Match` on GetObject and DeleteObject,
  `x-amz-copy-source-if-match`) behave as on Floci for general-purpose buckets.
