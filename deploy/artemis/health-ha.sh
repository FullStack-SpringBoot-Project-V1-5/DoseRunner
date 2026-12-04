#!/bin/bash
set -eu

case "${ARTEMIS_HA_ROLE:-}" in
    primary) expected_active=true ;;
    backup) expected_active=false ;;
    *) exit 1 ;;
esac
response=$(curl --silent --show-error --fail --max-time 3 \
    --user "${ARTEMIS_USER}:${ARTEMIS_PASSWORD}" \
    -H 'Origin: http://localhost:8161' -H 'Content-Type: application/json' \
    --data '{"type":"read","mbean":"org.apache.activemq.artemis:broker=\"0.0.0.0\"","attribute":["Active","ReplicaSync"]}' \
    http://localhost:8161/console/jolokia)
[[ $response =~ \"status\":200 ]]
[[ $response =~ \"Active\":${expected_active} ]]
# A primary can serve before replication completes; only the backup health gates HA readiness.
if [[ $ARTEMIS_HA_ROLE == backup ]]; then
    [[ $response =~ \"ReplicaSync\":true ]]
fi
