#!/usr/bin/env python3
"""Render-only regression for opt-in HA isolation; never starts containers."""
import json
import os
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[2]


def render(ha=False):
    command = ["docker", "compose", "--env-file", "/dev/null", "-f", "deploy/compose/docker-compose.yml"]
    if ha:
        command += ["-f", "deploy/compose/docker-compose.ha.yml"]
    environment = {key: value for key, value in os.environ.items()
                   if not key.startswith(("COMPOSE_", "ARTEMIS_", "SPRING_ARTEMIS_"))}
    environment["ARTEMIS_CLUSTER_PASSWORD"] = "c018-render-test-secret"
    return json.loads(subprocess.check_output(command + ["--profile", "*", "config", "--format", "json"], cwd=ROOT, env=environment))


single = render()
pair = render(True)
assert single["name"] == "doserunner" and pair["name"] == "doserunner-ha"
assert "artemis-backup" not in single["services"]
assert single["services"]["artemis"]["entrypoint"][-1].endswith("/start-broker.sh")
assert single["services"]["dispatch-service"]["environment"]["SPRING_ARTEMIS_BROKER_URL"] == "tcp://artemis:61616"
assert not any(v["type"] == "volume" for v in single["services"]["artemis"]["volumes"])
for service, role in (("artemis", "primary"), ("artemis-backup", "backup")):
    broker = pair["services"][service]
    assert broker["image"] == "apache/activemq-artemis:2.44.0"
    assert broker["environment"]["ARTEMIS_HA_ROLE"] == role
    assert broker["environment"]["ANONYMOUS_LOGIN"] == "false"
    volumes = [v for v in broker["volumes"] if v["type"] == "volume"]
    assert [(v["source"], v["target"]) for v in volumes] == [(f"artemis-{role}-data", "/var/lib/artemis-instance")]
    assert all(p["host_ip"] == "127.0.0.1" for p in broker["ports"])
    assert "health-ha.sh" in broker["healthcheck"]["test"][-1]
for name in ("dispatch-service", "robot-sim", "order-service", "custody-service", "identity-service"):
    service = pair["services"][name]
    assert service["profiles"] == ["applications"] and not service.get("ports")
    url = service["environment"]["SPRING_ARTEMIS_BROKER_URL"]
    assert url.startswith("(tcp://artemis:61616,tcp://artemis-backup:61616)?")
    assert "ha=true" in url and "reconnectAttempts=-1" in url and "initialConnectAttempts=0" in url
    assert service["depends_on"]["artemis-backup"]["condition"] == "service_healthy"
assert pair["services"]["postgres"]["profiles"] == ["applications"]
assert not pair["services"]["postgres"].get("ports")
print("PASS: default single broker preserved; HA pair isolated with separate volumes, finite initial attempts and synchronization gate")
