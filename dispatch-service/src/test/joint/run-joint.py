#!/usr/bin/env python3
"""Verify C021 against a pinned, disposable Chbel source archive."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import xml.etree.ElementTree as ET

REVISION = "cc4a8d5280e772245eda28d340c051731b1ad824"

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", required=True, type=Path, help="GitHub tarball for the documented pinned revision")
    parser.add_argument("--evidence", required=True, type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[4]
    evidence = args.evidence.resolve()
    if evidence.exists() or evidence.is_relative_to(root):
        parser.error("evidence must be a new directory outside the repository")
    evidence.mkdir(parents=True)
    work = evidence / "chbel"
    work.mkdir()
    with tarfile.open(args.archive) as archive:
        for member in archive.getmembers():
            member.name = "/".join(member.name.split("/")[1:])
            if member.name:
                archive.extract(member, work, filter="data")
    fixture = Path(__file__).with_name("C021SagaIT.java")
    shutil.copyfile(fixture, work / "order-service/src/test/java/tn/rnu/eniso/doserunner/order/C021SagaIT.java")
    shutil.copyfile(root / "deploy/artemis/broker.xml", work / "deploy/artemis/broker.xml")
    inputs = [fixture, root / "deploy/artemis/broker.xml", args.archive]
    for module in ["dispatch-service", "dispatch-strategy-spi", "dispatch-strategy-v2"]:
        inputs.extend((root / module / "target/classes").rglob("*.class"))
    command = ["rtk", "proxy", "repowise", "distill", "./mvnw", "-B", "-ntp",
        "-Dmaven.repo.local=/tmp/doserunner-maven/repository", "-pl", "order-service", "-am",
        "-Dtest=NoC021UnitTests", "-Dsurefire.failIfNoSpecifiedTests=false",
        "-Dit.test=C021SagaIT,DispatchArbitrationIT", "-Dfailsafe.failIfNoSpecifiedTests=false",
        "-Dc021.root=" + str(root), "verify"]
    (evidence / "inputs.json").write_text(json.dumps({"revision": REVISION, "command": command,
        "sha256": {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in inputs}}, indent=2))
    env = dict(os.environ, JAVA_HOME="/run/current-system/sw/lib/openjdk", MAVEN_USER_HOME="/tmp/doserunner-maven")
    with (evidence / "maven.log").open("w") as log:
        result = subprocess.run(command, cwd=work, env=env, stdout=log, stderr=subprocess.STDOUT)
    reports = evidence / "reports"
    reports.mkdir()
    suites = []
    for report in work.glob("order-service/target/failsafe-reports/TEST-*.xml"):
        shutil.copyfile(report, reports / report.name)
        suite = ET.parse(report).getroot()
        suites.append({key: suite.get(key) for key in ["name", "tests", "failures", "errors", "skipped"]})
    passed = result.returncode == 0 and len(suites) == 2 and all(int(s[k]) == 0
        for s in suites for k in ["failures", "errors", "skipped"])
    outcome = {"passed": passed, "exit_code": result.returncode, "suites": suites}
    (evidence / "result.json").write_text(json.dumps(outcome, indent=2))
    print(json.dumps(outcome, indent=2))
    raise SystemExit(0 if passed else 1)

if __name__ == "__main__":
    main()
