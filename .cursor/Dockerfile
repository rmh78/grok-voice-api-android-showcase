# Pre-warmed Android build environment for Cursor Cloud Agents.
# Mirrors the toolchain installed by .github/workflows/ci.yml so cloud runs do
# not download the JDK, the Android SDK, or Gradle dependencies from scratch.
FROM ubuntu:24.04

ENV DEBIAN_FRONTEND=noninteractive

SHELL ["/bin/bash", "-o", "pipefail", "-c"]

RUN apt-get update \
 && apt-get install -y --no-install-recommends \
      openjdk-17-jdk-headless \
      git \
      curl \
      unzip \
      ca-certificates \
      bash \
      procps \
      sudo \
 && rm -rf /var/lib/apt/lists/*

# Resolve the JDK 17 home without hard-coding the architecture (amd64/arm64).
RUN set -eux; \
    jdk_home="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"; \
    ln -sfn "$jdk_home" /usr/lib/jvm/default-java; \
    test -x /usr/lib/jvm/default-java/bin/javac

ENV JAVA_HOME=/usr/lib/jvm/default-java
ENV ANDROID_HOME=/opt/android-sdk
ENV ANDROID_SDK_ROOT=/opt/android-sdk
ENV PATH=$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$JAVA_HOME/bin:$PATH

ARG ANDROID_CMDLINE_TOOLS_URL=https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip

RUN set -eux; \
    curl -fsSL "$ANDROID_CMDLINE_TOOLS_URL" -o /tmp/cmdline-tools.zip; \
    mkdir -p "$ANDROID_HOME/cmdline-tools"; \
    unzip -q /tmp/cmdline-tools.zip -d /tmp/cmdline-tools-extract; \
    mv /tmp/cmdline-tools-extract/cmdline-tools "$ANDROID_HOME/cmdline-tools/latest"; \
    rm -rf /tmp/cmdline-tools.zip /tmp/cmdline-tools-extract

# Exact SDK packages used by CI.
RUN set -eux; \
    yes | sdkmanager --licenses > /dev/null || true; \
    sdkmanager --install \
      "platform-tools" \
      "platforms;android-37.1" \
      "build-tools;36.0.0"

RUN chmod -R a+rX "$ANDROID_HOME"

# Cursor runs build and agent commands as the `ubuntu` user, so make sure it
# exists in this custom base image, with passwordless sudo for tool installs.
RUN set -eux; \
    id -u ubuntu > /dev/null 2>&1 || useradd -m -s /bin/bash ubuntu; \
    usermod -aG sudo ubuntu; \
    echo "ubuntu ALL=(ALL) NOPASSWD:ALL" > /etc/sudoers.d/ubuntu; \
    chmod 0440 /etc/sudoers.d/ubuntu
