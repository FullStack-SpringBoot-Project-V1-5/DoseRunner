#!/bin/bash
set -eu

case "${ARTEMIS_HA_ROLE:-}" in
    primary) peer=backup; policy='<check-for-active-server>true</check-for-active-server>' ;;
    backup) peer=primary; policy='<allow-failback>false</allow-failback>' ;;
    *) echo 'ARTEMIS_HA_ROLE must be primary or backup' >&2; exit 1 ;;
esac
# Restrict the cluster secret alphabet so it can be inserted into XML without escaping.
if [[ ! ${ARTEMIS_CLUSTER_PASSWORD:-} =~ ^[A-Za-z0-9_-]{16,128}$ ]]; then
    echo 'ARTEMIS_CLUSTER_PASSWORD must contain 16..128 letters, digits, underscores or hyphens' >&2
    exit 1
fi
export C018_PEER="$peer" C018_ROLE_POLICY="$policy"
mkdir -p ./etc-override
umask 077
awk '
    /<\/core>/ {
        while ((getline fragment < "/opt/doserunner/ha.xml") > 0) {
            gsub(/@ROLE@/, ENVIRON["ARTEMIS_HA_ROLE"], fragment)
            gsub(/@PEER@/, ENVIRON["C018_PEER"], fragment)
            gsub(/@ROLE_POLICY@/, ENVIRON["C018_ROLE_POLICY"], fragment)
            gsub(/@CLUSTER_PASSWORD@/, ENVIRON["ARTEMIS_CLUSTER_PASSWORD"], fragment)
            print fragment
        }
    }
    { print }
' /opt/doserunner/broker.xml > ./etc-override/broker.xml
exec /bin/bash /opt/doserunner/start-broker.sh "$@"
