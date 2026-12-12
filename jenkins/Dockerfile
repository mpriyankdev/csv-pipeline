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

# AWS CLI v2
RUN curl -fsSL -o /tmp/awscli.zip https://awscli.amazonaws.com/awscli-exe-linux-x86_64.zip \
 && unzip -q /tmp/awscli.zip -d /tmp && /tmp/aws/install && rm -rf /tmp/aws /tmp/awscli.zip

USER jenkins

# Plugins + Configuration-as-Code
COPY plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt
COPY casc/ /var/jenkins_home/casc/
ENV CASC_JENKINS_CONFIG=/var/jenkins_home/casc \
    JAVA_OPTS="-Djenkins.install.runSetupWizard=false"
