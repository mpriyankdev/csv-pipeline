# 0016 — Hardening: 1 GB files, poison messages, JVM settings, base image

**Status:** Accepted (Phase 9, 2026-12-14)

## Context
NFR1 promises files up to 1 GB; until Phase 9 only 200 MB had been tried. NFR3 sends failures to a DLQ after
3 attempts, which is right for errors that may pass, and wrong for messages that can never be processed.
Cold start had never been measured. Every CD build was UNSTABLE because of HIGH findings in the AWS base
image. Phase 9 measured first and changed only what the numbers justified.

## Decisions

### 1 GB files: duplicate table at 3/4, function at 2048 MB / 180 s
- **Measured worst case:** the narrowest valid rows (~61 bytes) give 17.6 M rows per GB. The duplicate-id table
  (ADR 0009, the only memory that grows with the file) doubled at 1/2 full to 2^26 slots: 512 MB, plus the old
  table while copying. At 1024 MB the function died silently twice and the job stayed IN_PROGRESS.
- **The table now grows at 3/4 full.** Worst case 2^25 slots (256 MB, ~384 MB while doubling). Linear probing at
  3/4 still needs only a few probes per lookup; the tests pin the growth points.
- **2048 MB, 180 s timeout**, both environments, held by a `tofu test` run. On AWS, CPU is proportional to
  memory: 1024 MB is ~0.6 vCPU, which would need 60–90 s for the worst file against the old 60 s timeout.
  2048 MB is ~1.2 vCPU, about half the duration: roughly the same cost per file, 4x margin. The job lease
  (timeout + 30 s) and the visibility timeout (6x timeout) follow automatically (ADR 0010).
- **Measured on Floci, 2048 MB:** narrow 1 GB (17.6 M rows) 40 s and ~0.8 GiB peak; wide 1 GB (9.6 M rows) ~30 s.
  `ROW_STYLE=narrow scripts/large-file-local.sh 1024` repeats it.

### Poison messages go straight to the DLQ
- A message that is not a readable S3 notification (not JSON, no `Records`, no bucket/key/eTag/eventTime, invalid
  time or key encoding) raises `UnreadableMessageException`. The handler sends it to the DLQ at once and reports
  it as handled. Before, it took 3 deliveries x 18 minutes of visibility: ~54 minutes until the DLQ alarm.
- **Only these.** A failure while processing (S3 down, a bug) is still retried: from inside the function, a
  temporary and a permanent failure look alike there. Only a message we cannot even read is certainly hopeless.
- The body is kept unchanged; `poisonReason` and `originalMessageId` travel as message attributes.
- **If the DLQ cannot be reached**, the message is reported as failed and takes the normal path. Never lost.
- A `DeadLetters` port with an SQS adapter, contract-tested on the fake and on Floci like the other ports. IAM:
  `sqs:SendMessage` on the DLQ only, asserted by `tofu test`. Smoke step 5 sends a poison message on every
  deployment and expects it in the DLQ within 60 s (it takes 1–2 s).
- Poison messages are never redriven: they would come straight back. The runbook says read, then delete.

### JVM: full tiered JIT instead of the Lambda C1-only default
- **Found:** for on-demand functions, the Lambda Java runtime's bootstrap adds `-XX:TieredStopAtLevel=1` (C1 only)
  and its own AOT cache (`/var/lang/app.aot`). It decides by `AWS_LAMBDA_INITIALIZATION_TYPE`, which **Floci does
  not set**: until Phase 9 every local measurement used a JVM that AWS never runs. Established with the runtime
  emulator in the image and `jcmd VM.flags`.
- **Measured** (narrow 1 GB file / cold start on Floci at AWS parity):

  | JIT | 1 GB file | Cold start |
  |---|---|---|
  | C1 only (AWS default) | 95 s | ~2.8 s |
  | C1 + C2 | 40 s | ~3.2 s |

  C1-only is tuned for short request/response functions. For an asynchronous pipeline nobody waits on a cold
  start, while every large file pays the slower code, in duration (cost) and in timeout margin.
- **`JAVA_TOOL_OPTIONS=-XX:+TieredCompilation` in the Dockerfile.** With an explicit tiered flag, the bootstrap
  leaves out only its C1 default; heap (85 % of memory), serial GC and AOT cache stay. Not
  `AWS_LAMBDA_JAVA_TOOL_OPTIONS`: that drops every default, heap included (14 GB in the emulator, which has no
  memory limit). The flag lives in the image, next to the pinned base whose bootstrap it relies on.
- **`envs/local` sets `AWS_LAMBDA_INITIALIZATION_TYPE=on-demand`**, so Floci's JVM starts like AWS's (`tofu test`).
- **The function logs its real JVM settings** once per cold start; smoke step 6 requires JIT level 4.
  Mutation-checked: without the Dockerfile flag, step 6 fails with "level 1".
- **Not done:** lazy Spring initialisation (no gain measured: in a Lambda the first request is part of the cold
  start anyway). An AOT cache of our own classes: the runtime loads our jars with its own class loader, and the
  Java 25 AOT cache only holds classes of the built-in loaders. SnapStart does not support container images.

### Base image: upgrade only for a reason
- The 30 fixable HIGH findings are OS packages of `public.ecr.aws/lambda/java:25` (glibc, krb5-libs, rpm, …).
  Fixed packages exist in Amazon Linux 2023, but AWS had not yet rebuilt the image with them: the newest digest
  (2026-12-14) had the same 30 findings, the same Java (Corretto 25.0.5.1.2) and the same bootstrap.
- We keep the pinned digest and stay UNSTABLE, which is the honest signal. A new digest is a change with risk (it
  can change the bootstrap behaviour above) and is taken when it brings fixes. Runbook: base image check.

## Consequences
- \+ The worst-case 1 GB file is processed in ~40 s on Floci with ~1.2 GiB of headroom, and the setup that makes
  it so is tested (tofu sizing run, smoke step 6).
- \+ A poison message reaches someone in minutes, with its reason, instead of after ~54 minutes.
- \+ Local runs now start the JVM like AWS does; measurements made before Phase 9 slice 3 (C1 + C2, no AOT
  cache) are not comparable with AWS.
- − About 0.4 s more per cold start, and 2048 MB costs twice as much per second as 1024 MB (but files finish in
  about half the time).
- − A message reaches the DLQ by retries only after ~54 minutes (visibility 18 min x 3); that path is now only
  for errors that might pass.
- − The JIT setting depends on an undocumented bootstrap detail. Smoke step 6 is what catches a change.
- − **Floci does not enforce the function timeout:** a runaway invocation is not stopped and logs nothing; only
  the lease and SQS redelivery end it. Timeout behaviour cannot be observed locally, only reasoned about.
- − CD stays UNSTABLE until AWS publishes a base image with the OS fixes.
