# syntax=docker/dockerfile:1
FROM maven:3.9.16-eclipse-temurin-25
RUN apt-get update \
 && apt-get install -y --no-install-recommends libsodium23 gcc libc6-dev make \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /src
