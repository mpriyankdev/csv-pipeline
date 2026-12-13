# Jenkins controller (runs on JDK 21, the supported controller JVM) with build tools baked in:
# JDK 25 (for our builds), Maven, OpenTofu, AWS CLI v2, Docker CLI.
FROM eclipse-temurin:25-jdk AS jdk25

FROM jenkins/jenkins:lts-jdk21
USER root

ARG MAVEN_VERSION=3.9.16
ARG TOFU_VERSION=1.13.11

RUN apt-get update \
 && apt-get install -y --no-install-recommends curl unzip ca-certificates gnupg jq \
 # Docker CLI only (the daemon is the host's, via the mounted socket)
 && install -m 0755 -d /etc/apt/keyrings \
 && curl -fsSL https://download.docker.com/linux/debian/gpg -o /etc/apt/keyrings/docker.asc \
 && echo "deb [signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/debian $(. /etc/os-release && echo $VERSION_CODENAME) stable" > /etc/apt/sources.list.d/docker.list \
 && apt-get update && apt-get install -y --no-install-recommends docker-ce-cli docker-buildx-plugin \
 && rm -rf /var/lib/apt/lists/*

# JDK 25 for builds
COPY --from=jdk25 /opt/java/openjdk /opt/jdk-25

# Maven
RUN curl -fsSL https://archive.apache.org/dist/maven/maven-3/${MAVEN_VERSION}/binaries/apache-maven-${MAVEN_VERSION}-bin.tar.gz \
    | tar -xz -C /opt && ln -s /opt/apache-maven-${MAVEN_VERSION} /opt/maven

# OpenTofu
RUN curl -fsSL -o /tmp/tofu.zip https://github.com/opentofu/opentofu/releases/download/v${TOFU_VERSION}/tofu_${TOFU_VERSION}_linux_amd64.zip \
 && unzip -q /tmp/tofu.zip tofu -d /usr/local/bin && rm /tmp/tofu.zip

# Trivy (CI security scans, ADR 0013). A scanner is itself a supply-chain target: pinned version AND pinned
# SHA-256 of the tarball (from the release's checksums file), so a rebuild can never get different bytes.
ARG TRIVY_VERSION=0.76.2
ARG TRIVY_SHA256=bc0fc726e017b8927a62b2d3531d7a84ee01769daf5c99ed866dced54089fdbf
RUN curl -fsSL -o /tmp/trivy.tgz https://github.com/aquasecurity/trivy/releases/download/v${TRIVY_VERSION}/trivy_${TRIVY_VERSION}_Linux-64bit.tar.gz \
 && echo "${TRIVY_SHA256}  /tmp/trivy.tgz" | sha256sum -c - \
 && tar -xzf /tmp/trivy.tgz -C /usr/local/bin trivy && rm /tmp/trivy.tgz

# AWS CLI v2
RUN curl -fsSL -o /tmp/awscli.zip https://awscli.amazonaws.com/awscli-exe-linux-x86_64.zip \
 && unzip -q /tmp/awscli.zip -d /tmp && /tmp/aws/install && rm -rf /tmp/aws /tmp/awscli.zip

USER jenkins

# Plugins + Configuration-as-Code
COPY plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt
# Not under /var/jenkins_home: that is a named volume, which Docker fills from the image only when the volume
# is first created. A copy there goes stale, and config changes would silently never arrive.
COPY casc/ /usr/share/jenkins/casc/
ENV CASC_JENKINS_CONFIG=/usr/share/jenkins/casc \
    JAVA_OPTS="-Djenkins.install.runSetupWizard=false"
