FROM ubuntu:24.04

RUN apt-get update \
    && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
        libraw-bin imagemagick python3 python3-numpy \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /work
