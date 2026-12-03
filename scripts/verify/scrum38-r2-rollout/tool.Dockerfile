# SCRUM-38 격리 점검의 "배포 호스트" 대역: Ubuntu 24.04의 bash·curl·jq·openssl과 docker CLI.
FROM docker:cli AS cli

FROM ubuntu:24.04
ENV LANG=C.UTF-8 LC_ALL=C.UTF-8
RUN apt-get update \
    && apt-get install -y --no-install-recommends bash ca-certificates curl jq openssl shellcheck \
    && rm -rf /var/lib/apt/lists/*
COPY --from=cli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=cli /usr/local/libexec/docker/cli-plugins/docker-compose /usr/local/libexec/docker/cli-plugins/docker-compose
