# syntax=docker/dockerfile:1
#
# A local Jenkins that can build Java, Node and Docker projects. Nothing here belongs to one project: a project
# brings its own Jenkinsfile and only needs the tools below.
#
# Jenkins itself runs on Java 21 (Jenkins 2.555.1 and later no longer start on Java 17). The projects are built
# with the JDK 17 that sits next to it, which a Jenkinsfile selects with $JAVA17_HOME.
# The tool images below are only used as a source to copy files from: no installer script is downloaded and run.
ARG JENKINS_TAG=2.580.3-lts-jdk21
ARG JDK_IMAGE=eclipse-temurin:17-jdk-jammy
ARG NODE_IMAGE=node:22-bookworm-slim
ARG DOCKER_CLI_IMAGE=docker:28.4.0-cli

FROM ${JDK_IMAGE} AS jdk17
FROM ${NODE_IMAGE} AS node
FROM ${DOCKER_CLI_IMAGE} AS docker-cli

FROM jenkins/jenkins:${JENKINS_TAG}

USER root

# JDK 17 for the projects (JAVA17_HOME; Jenkins keeps running on its own JDK 21).
COPY --from=jdk17 /opt/java/openjdk /opt/java/jdk17

# Node 22 with npm.
COPY --from=node /usr/local/bin/node /usr/local/bin/node
COPY --from=node /usr/local/lib/node_modules /usr/local/lib/node_modules
RUN ln -s /usr/local/lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm \
 && ln -s /usr/local/lib/node_modules/npm/bin/npx-cli.js /usr/local/bin/npx

# Docker CLI, buildx and compose. There is no Docker daemon in this image: it talks to the one behind /var/run/docker.sock
# (see docker-compose.yml, and the security note in guides/OPERATIONS.md).
COPY --from=docker-cli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=docker-cli /usr/local/libexec/docker/cli-plugins/docker-buildx /usr/local/libexec/docker/cli-plugins/docker-buildx
COPY --from=docker-cli /usr/local/libexec/docker/cli-plugins/docker-compose /usr/local/libexec/docker/cli-plugins/docker-compose

ENV JAVA17_HOME=/opt/java/jdk17 \
    LANG=C.UTF-8 \
    TZ=UTC

USER jenkins

# Plugins, all pinned to an exact version (see plugins.txt).
COPY --chown=jenkins:jenkins plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt
