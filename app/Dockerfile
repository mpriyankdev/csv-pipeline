# Lambda container image for csv-converter (ADR 0002, ADR 0008).
# Input: the CI artifact target/csv-converter-<version>-lambda.zip (lib/*.jar). Nothing is compiled here.
#
# Base image pinned by digest: a tag such as :25 can be re-pointed upstream at any time, a digest cannot.
# To upgrade: docker pull public.ecr.aws/lambda/java:25, take the new digest, test, commit.
FROM public.ecr.aws/lambda/java:25@sha256:4f4049dc1284ed11bb0f25632d249e6155508fe7f6c5dd3b0504530c0c58abd1

ARG APP_ZIP=target/csv-converter-*-lambda.zip
ARG VERSION=dev
ARG GIT_SHA=unknown
ARG ARTIFACT_SHA256=unknown

# The runtime puts /var/task/lib/*.jar on the classpath. The image has no unzip, but the JDK's jar tool reads zips.
COPY ${APP_ZIP} /tmp/app.zip
RUN cd "${LAMBDA_TASK_ROOT}" && jar xf /tmp/app.zip && rm /tmp/app.zip

# FunctionInvoker looks for the Spring Boot class to start here (a thin jar has no Start-Class manifest entry).
ENV MAIN_CLASS=com.acmebank.csvconverter.CsvConverterApplication

# Full tiered JIT (C1 + C2), not the platform's C1-only default (ADR 0016). On AWS the runtime's bootstrap adds
# -XX:TieredStopAtLevel=1 for on-demand functions: ~0.5 s faster cold starts, but 2.6x slower on a 1 GB file
# (95 s instead of 37 s). An explicit tiered flag makes the bootstrap leave out only that default; heap (85 %),
# serial GC and its AOT cache stay. Not AWS_LAMBDA_JAVA_TOOL_OPTIONS: that would drop all defaults, heap included.
ENV JAVA_TOOL_OPTIONS="-XX:+TieredCompilation"

# Traceability (NFR6): which build produced this image.
LABEL org.opencontainers.image.title="csv-converter" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${GIT_SHA}" \
      com.acmebank.artifact.sha256="${ARTIFACT_SHA256}"

CMD ["org.springframework.cloud.function.adapter.aws.FunctionInvoker::handleRequest"]
