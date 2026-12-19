#!/usr/bin/env bash
# Runs Maven inside a Java 25 toolchain container (libsodium + gcc for the FFM and libroute tests).
# Testcontainers reaches the host Docker daemon through the mounted socket.
#   deploy/toolchain/mvn.sh -B -ntp verify
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
IMAGE=doserunner/toolchain:25
docker build -q -t "$IMAGE" "$ROOT/deploy/toolchain" >/dev/null
MSYS_NO_PATHCONV=1 docker run --rm \
  -v "$ROOT":/src -w /src \
  -v doserunner-m2:/root/.m2 \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  -e TESTCONTAINERS_RYUK_DISABLED="${TESTCONTAINERS_RYUK_DISABLED:-false}" \
  -e DOSERUNNER_NATIVE_REQUIRED="${DOSERUNNER_NATIVE_REQUIRED:-true}" \
  --add-host host.docker.internal:host-gateway \
  "$IMAGE" bash -c 'make -C native clean all test >/dev/null && export LD_LIBRARY_PATH=/src/native && mvn "$@"' _ "$@"
