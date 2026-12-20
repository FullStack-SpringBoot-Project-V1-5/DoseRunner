#!/usr/bin/env python3
"""Run the real native/dispatch/broker/simulator I5 demo in a disposable source copy."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--evidence", required=True, type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[4]
    evidence = args.evidence.resolve()
    simulator = root / "robot-sim/target/robot-sim-0.1.0-SNAPSHOT.jar"
    if evidence.exists() or evidence.is_relative_to(root):
        parser.error("evidence must be a new directory outside the repository")
    if not simulator.is_file():
        parser.error("run full Maven verify first to package the current simulator")
    work = evidence / "work"
    work.mkdir(parents=True)
    for name in ["pom.xml", "mvnw", "mvnw.cmd", ".mvn"]:
        source = root / name
        if source.is_dir():
            shutil.copytree(source, work / name)
        else:
            shutil.copy2(source, work / name)
    modules = [module.text for module in ET.parse(root / "pom.xml").findall("{*}modules/{*}module")]
    for name in modules + ["native"]:
        shutil.copytree(root / name, work / name, ignore=shutil.ignore_patterns("target", "__pycache__", ".env", "secrets"))
    shutil.copytree(root / "deploy/artemis", work / "deploy/artemis")
    fixture = Path(__file__).with_name("NativeRoutingI5IT.java")
    shutil.copy2(fixture, work / "dispatch-service/src/test/java/tn/rnu/eniso/doserunner/dispatch/NativeRoutingI5IT.java")
    command = ["rtk", "proxy", "repowise", "distill", "./mvnw", "-B", "-ntp",
               "-Dmaven.repo.local=/tmp/doserunner-maven/repository", "-pl", "dispatch-service", "-am",
               "-Dtest=NoI5UnitTests", "-Dsurefire.failIfNoSpecifiedTests=false",
               "-Dit.test=NativeRoutingI5IT", "-Dfailsafe.failIfNoSpecifiedTests=false",
               "-Di5.simulator.jar=" + str(simulator), "-Di5.evidence=" + str(evidence), "verify"]
    inputs = [p for name in modules + ["native"] for p in (work / name).rglob("*") if p.is_file()]
    (evidence / "inputs.json").write_text(json.dumps({"chouket_revision": "7b6d98ebac19ea5567bc6580f1272142f0e05435",
        "command": command, "simulator_sha256": hashlib.sha256(simulator.read_bytes()).hexdigest(),
        "sha256": {str(p.relative_to(work)): hashlib.sha256(p.read_bytes()).hexdigest() for p in inputs}}, indent=2))
    with (evidence / "maven.log").open("w") as log:
        result = subprocess.run(command, cwd=work, env=os.environ.copy(), stdout=log, stderr=subprocess.STDOUT)
    reports = evidence / "reports"
    reports.mkdir()
    suites = []
    for report in work.glob("dispatch-service/target/failsafe-reports/TEST-*NativeRoutingI5IT.xml"):
        shutil.copy2(report, reports / report.name)
        suites.append({k: ET.parse(report).getroot().get(k) for k in ["name", "tests", "failures", "errors", "skipped"]})
    passed = result.returncode == 0 and len(suites) == 1 and int(suites[0]["tests"]) == 3 and all(
        int(suites[0][k]) == 0 for k in ["failures", "errors", "skipped"])
    outcome = {"passed": passed, "exit_code": result.returncode, "suites": suites}
    (evidence / "result.json").write_text(json.dumps(outcome, indent=2))
    print(json.dumps(outcome, indent=2))
    raise SystemExit(0 if passed else 1)


if __name__ == "__main__":
    main()
