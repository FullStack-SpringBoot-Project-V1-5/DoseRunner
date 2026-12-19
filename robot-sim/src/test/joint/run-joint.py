#!/usr/bin/env python3
"""Run the simulator -> Chbel saga check in an isolated, pinned Git archive."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tarfile
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--revision", default="7ac1d23c0ef2821c45238277ecdc3bdeb4e25980")
    parser.add_argument("--archive", type=Path, help="GitHub tarball for the pinned revision instead of a local Git object")
    parser.add_argument("--evidence", required=True, type=Path, help="New directory outside the repository")
    parser.add_argument("--sim-classes", type=Path, help="Immutable copy of the current simulator classes, if needed")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[4]
    evidence = args.evidence.resolve()
    if evidence.is_relative_to(root) or evidence.exists():
        parser.error("evidence must be a new directory outside the repository")
    if not re.fullmatch(r"[0-9a-f]{40}", args.revision):
        parser.error("revision must be a full commit SHA")
    if args.archive and not args.archive.is_file():
        parser.error("archive must be an existing GitHub tarball for revision")
    classes = (args.sim_classes or root / "robot-sim/target/classes").resolve()
    if not (classes / "tn/rnu/eniso/doserunner/robotsim/messaging/MissionAbortedPublisher.class").is_file():
        parser.error("compile the current robot-sim before running joint verification")
    evidence.mkdir(parents=True)
    work = evidence / "chbel"
    work.mkdir()
    archive = args.archive.read_bytes() if args.archive else subprocess.run(
        ["rtk", "proxy", "git", "archive", args.revision], cwd=root, capture_output=True, check=True).stdout
    with tarfile.open(fileobj=io.BytesIO(archive)) as source:
        for member in source.getmembers():
            if args.archive:
                member.name = "/".join(member.name.split("/")[1:])
            if member.name:
                source.extract(member, work, filter="data")
    fixture = Path(__file__).with_name("C020SagaIT.java")
    shutil.copyfile(fixture, work / "order-service/src/test/java/tn/rnu/eniso/doserunner/order/C020SagaIT.java")
    inputs = list((root / "robot-sim/src/main").rglob("*")) + list(classes.rglob("*.class")) + [fixture, Path(__file__)]
    if args.archive:
        inputs.append(args.archive)
    manifest = {"chbel_revision": args.revision, "simulator_head": subprocess.check_output(
        ["rtk", "proxy", "git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
        "inputs": {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in inputs if p.is_file()}}
    (evidence / "inputs.json").write_text(json.dumps(manifest, indent=2) + "\n")
    env = dict(os.environ, JAVA_HOME="/run/current-system/sw/lib/openjdk", MAVEN_USER_HOME="/tmp/doserunner-maven")
    command = ["rtk", "proxy", "repowise", "distill", "./mvnw", "-B", "-ntp",
               "-Dmaven.repo.local=/tmp/doserunner-maven/repository", "-pl", "order-service", "-am",
               "-Dtest=NoC020UnitTests", "-Dsurefire.failIfNoSpecifiedTests=false",
               "-Dit.test=C020SagaIT,OrderSagaIT,DispatchArbitrationIT", "-Dfailsafe.failIfNoSpecifiedTests=false",
               "-Dc020.sim.classes=" + str(classes), "verify"]
    manifest["command"] = command
    (evidence / "inputs.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print("Joint verification against", args.revision, "in", work, flush=True)
    with (evidence / "maven-distilled.log").open("w") as log:
        result = subprocess.run(command, cwd=work, env=env, stdout=log, stderr=subprocess.STDOUT)
    reports = evidence / "reports"
    reports.mkdir()
    suites = []
    for report in work.glob("order-service/target/failsafe-reports/TEST-*.xml"):
        shutil.copyfile(report, reports / report.name)
        suite = ET.parse(report).getroot()
        suites.append({k: suite.get(k) for k in ["name", "tests", "failures", "errors", "skipped"]})
    passed = result.returncode == 0 and len(suites) == 3 and all(
        int(s[k]) == 0 for s in suites for k in ["failures", "errors", "skipped"])
    outcome = {"passed": passed, "exit_code": result.returncode, "suites": suites}
    (evidence / "result.json").write_text(json.dumps(outcome, indent=2) + "\n")
    print(json.dumps(outcome, indent=2))
    raise SystemExit(0 if passed else 1)


if __name__ == "__main__":
    main()
