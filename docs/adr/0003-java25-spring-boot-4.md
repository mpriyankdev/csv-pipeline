# 0003 — Java 25 + Spring Boot 4.2 + Spring Cloud Function

**Status:** Accepted

## Context
Learning goal: the latest LTS Java and Spring. Java 21 is the fallback if any component fails on 25.

## Verification (Phase 1 spike, 2026-12-12)
| Component | Version | Java 25 OK |
|---|---|---|
| Lambda base image | `public.ecr.aws/lambda/java:25` (Corretto 25.0.5) | ✅ ran on Floci |
| Spring Boot | 4.2.0 | ✅ (baseline Java 17, supports 25) |
| Spring Cloud | 2026.0.0 (Function 5.1.0, built against Boot 4.2.0) | ✅ |
| AWS SDK for Java v2 | 2.60.x | ✅ |
| Maven | 3.9.9 locally | ✅ |
| Jenkins controller | LTS on JDK 21 (controller only; builds use a JDK 25 tool) | n/a |

## Decision
Java 25, Spring Boot 4.2.0, Spring Cloud 2026.0.0. Business logic is exposed as a
`java.util.function.Function` bean; `spring-cloud-function-adapter-aws` (`FunctionInvoker`) is the Lambda handler.

## Consequences
- Domain code has no AWS or Spring dependency and is unit-testable in isolation.
- Spring startup adds cold-start latency; measured in Phase 9, mitigations: lazy init, AOT, CDS.
