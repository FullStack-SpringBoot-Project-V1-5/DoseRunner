#!/usr/bin/env python3
"""Local probe preparation and infrastructure-read-only C019 verification."""
import argparse
import datetime as dt
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import time
import zipfile

ROOT = Path(__file__).resolve().parents[3]
JAVA = Path(os.environ.get("JAVA_HOME", "/run/current-system/sw/lib/openjdk")) / "bin"
IMAGE = "eclipse-temurin:25.0.5_8-jre"
LOCK_ROOT = Path("/tmp/doserunner-c019-locks")


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def validate_pair(project, pair, primary_paused=False):
    require(re.fullmatch(r"doserunner-c0(?:18|19)-[a-z0-9-]+", project), "Dedicated C018/C019 project required")
    volumes = []
    for service, container in pair.items():
        labels = container["Config"]["Labels"]
        require(labels.get("com.docker.compose.project") == project
                and labels.get("com.docker.compose.service") == service, "Compose ownership mismatch")
        state = container["State"]
        require(state.get("Running") is True and state.get("Paused") is (primary_paused and service == "artemis")
                and state.get("Restarting") is False and state.get("Dead") is False
                and container.get("RestartCount") == 0, "Already-running unambiguous pair required; never restart brokers")
        require(container["Config"]["Image"] == "apache/activemq-artemis:2.44.0", "Pinned C018 broker version required")
        mounts = [m for m in container["Mounts"] if m["Destination"] == "/var/lib/artemis-instance"]
        require(len(mounts) == 1 and mounts[0]["Type"] == "volume"
                and mounts[0]["Name"].startswith(project + "_"), "Separate project-owned persistent storage required")
        volumes.append(mounts[0]["Name"])
    require(len(set(volumes)) == 2, "Primary and backup must not share storage")


def validate_backup_history(logs):
    require("AMQ221037:" not in logs and "AMQ221007: Server is now active" not in logs,
            "Backup has already activated: preserve authoritative data and use a fresh pair; no automatic failback")


def require_session_lock(project):
    require(re.fullmatch(r"doserunner-c0(?:18|19)-[a-z0-9-]+", project), "Dedicated project required")
    directory = LOCK_ROOT.lstat()
    require(stat.S_ISDIR(directory.st_mode) and directory.st_uid == os.getuid() and directory.st_mode & 0o077 == 0,
            "Private owned lock directory required")
    descriptor = int(os.environ["C019_LOCK_FD"])
    info = os.fstat(descriptor)
    path = LOCK_ROOT / (project + ".lock")
    expected = path.lstat()
    require(stat.S_ISREG(expected.st_mode) and expected.st_uid == os.getuid() and expected.st_mode & 0o077 == 0
            and (info.st_dev, info.st_ino) == (expected.st_dev, expected.st_ino), "Session lock identity mismatch")
    # The operator shell retains this open description across every verification command.
    fcntl.flock(descriptor, fcntl.LOCK_EX | fcntl.LOCK_NB)


MANAGEMENT = 'curl -sf --max-time 3 --user "$ARTEMIS_USER:$ARTEMIS_PASSWORD" -H "Origin: http://localhost:8161" -H "Content-Type: application/json" --data \'{"type":"read","mbean":"org.apache.activemq.artemis:broker=\\"0.0.0.0\\"","attribute":["Active","Backup","ReplicaSync","NodeID"]}\' http://localhost:8161/console/jolokia'


def validate_replication(values):
    primary, backup = values["primary"], values["backup"]
    require(primary.get("Active") is True and primary.get("Backup") is False
            and primary.get("ReplicaSync") is True and backup.get("Active") is False
            and backup.get("Backup") is True and backup.get("ReplicaSync") is True
            and isinstance(primary.get("NodeID"), str) and bool(primary["NodeID"])
            and primary["NodeID"] == backup.get("NodeID"),
            "Already-synchronized primary/passive-backup pair required")


def validate_continuity(project, original, fresh, primary_paused=False):
    validate_pair(project, fresh, primary_paused)
    for service, container in fresh.items():
        expected = original[service]
        require(container["Id"] == expected["Id"] and container["State"]["StartedAt"] == expected["State"]["StartedAt"]
                and container["Config"] == expected["Config"]
                and sorted(container["Mounts"], key=lambda m: m["Destination"])
                    == sorted(expected["Mounts"], key=lambda m: m["Destination"])
                and container["HostConfig"]["RestartPolicy"] == expected["HostConfig"]["RestartPolicy"],
                "Broker identity/configuration changed during verification")


def validate_replays(rows, robot_logs):
    summary = next(row for row in rows if row["event"] == "ALL_SCENARIOS_PASSED")
    replays = [row for row in rows if row["event"] == "REPLAY_COMMITTED"]
    stages = {"active-before-failure", "active-after-failover", "completed"}
    require(len(replays) == 3 and {row["stage"] for row in replays} == stages
            and len({row["trace"] for row in replays}) == 3, "Missing unique replay send evidence")
    observations = []
    for row in replays:
        require(row["mission"] == summary["activeMission"] and row["seq"] == 1 and row["robot"] == "R-01",
                "Replay mission identity mismatch")
        sent = dt.datetime.fromisoformat(row["sentAt"])
        token = (f"MissionCommand replay acknowledged robot={row['robot']} mission={row['mission']} "
                 f"seq={row['seq']} traceId={row['trace']}")
        matches = [line for line in robot_logs.splitlines() if token in line
                   and line.split("traceId=", 1)[1].split()[0] == row["trace"]]
        matches = [line for line in matches if dt.datetime.fromisoformat(line.split()[0]) >= sent]
        require(matches, "Missing post-replay acknowledgment: " + row["stage"])
        acknowledged = dt.datetime.fromisoformat(matches[0].split()[0])
        completed = [dt.datetime.fromisoformat(line.split()[0]) for line in robot_logs.splitlines()
                     if f"Mission {row['mission']} completed by {row['robot']} " in line]
        require(len(completed) == 1, "Missing unique mission completion")
        if row["stage"] == "completed":
            require(completed[0] <= sent <= acknowledged, "Final replay must follow mission completion")
        else:
            require(acknowledged <= completed[0], "Active replay acknowledged after completion")
        observations.append(row | {"acknowledgedAt": acknowledged.isoformat(), "log": matches[0]})
    return observations


def run_command(command, command_log, timeout=30, env=None, check=True, combined=False, deadline=None, diagnostics=None):
    if command[0] == "docker":
        require(len(command) > 1 and (command[1] in ("inspect", "logs", "ps")
                or len(command) == 6 and command[1] == "exec" and command[3:5] == ["bash", "-c"]
                and command[5] == MANAGEMENT), "Docker infrastructure mutation is forbidden")
    if deadline is not None:
        timeout = min(timeout, deadline - time.monotonic())
    require(timeout > 0, "Command deadline expired")
    entry = {"at": dt.datetime.now(dt.timezone.utc).isoformat(), "argv": command}
    try:
        result = subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT if combined else subprocess.PIPE,
                                text=True, timeout=timeout, env=env)
        entry["exit"] = result.returncode
    except (subprocess.SubprocessError, OSError) as error:
        entry["error"] = str(error)
        raise
    finally:
        try:
            with command_log.open("a") as out:
                out.write(json.dumps(entry) + "\n")
        except Exception as error:
            message = f"Cannot write command transcript {command_log}: {error}"
            if diagnostics is not None:
                diagnostics.append(message)
            else:
                try:
                    print(message, file=sys.stderr)
                except Exception:
                    pass
    if check:
        require(result.returncode == 0, f"Command failed: {command}: {(result.stderr or result.stdout)[-3000:]}")
    return result.stdout


def poll_until(predicate, deadline, description, check=None):
    while True:
        require(time.monotonic() < deadline, "Timed out: " + description)
        ready = predicate()
        require(time.monotonic() < deadline, "Timed out: " + description)
        if ready:
            return
        if check:
            check()
        remaining = deadline - time.monotonic()
        require(remaining > 0, "Timed out: " + description)
        time.sleep(min(0.2, remaining))


def prepare(evidence):
    def run(command, **kwargs):
        return run_command(command, evidence / "commands.jsonl", **kwargs)

    runtime = evidence / "runtime"
    runtime.mkdir()
    classpath = []
    source_hashes = {}
    for module, alias in (("dispatch-service", "fleet"), ("order-service", "orders"), ("robot-sim", "robot")):
        archive = ROOT / module / "target" / f"{module}-0.1.0-SNAPSHOT.jar"
        require(archive.is_file(), f"Build {module} with Maven first")
        source_hashes[str(archive.relative_to(ROOT))] = hashlib.sha256(archive.read_bytes()).hexdigest()
        destination = runtime / alias
        with zipfile.ZipFile(archive) as jar:
            for entry in jar.infolist():
                if entry.filename.startswith(("BOOT-INF/classes/", "BOOT-INF/lib/")) and not entry.is_dir():
                    relative = Path(entry.filename).relative_to("BOOT-INF")
                    output = destination / relative
                    output.parent.mkdir(parents=True, exist_ok=True)
                    output.write_bytes(jar.read(entry))
        # Explicit per-module migrations avoid mixing similarly named V1 files.
        (destination / "db").mkdir()
        if alias != "robot":
            shutil.copytree(destination / "classes/db/migration", destination / "db/migration")
        classpath.extend([str(destination / "classes"), str(destination / "lib/*")])
    source = Path(__file__).with_name("C019Probe.java")
    safety = source.with_name("C019ProbeSafety.java")
    for java_source in (source, safety):
        source_hashes[str(java_source.relative_to(ROOT))] = hashlib.sha256(java_source.read_bytes()).hexdigest()
    source_hashes[str(Path(__file__).relative_to(ROOT))] = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
    (evidence / "input-hashes.json").write_text(json.dumps(source_hashes, indent=2))
    run([str(JAVA / "javac"), "-cp", ":".join(classpath), "-d", str(runtime), str(source), str(safety)], timeout=60)
    (evidence / "probe-safety.log").write_text(run([str(JAVA / "java"), "-cp",
        str(runtime) + ":" + ":".join(classpath), "C019ProbeSafety"], timeout=30))
    container_cp = ":".join(["/probe"] + [p.replace(str(runtime), "/probe") for p in classpath])
    shutil.copyfile(ROOT / "robot-sim/target/robot-sim-0.1.0-SNAPSHOT.jar", runtime / "robot.jar")
    (evidence / "classpath").write_text(container_cp)


def validate_results(rows, robot_logs, robot_before, robot_after, failover):
    before = [r for r in rows if r["event"] == "PENDING_BEFORE_FAILURE"]
    after = [r for r in rows if r["event"] == "PENDING_SURVIVED"]
    require(len(before) == len(after) == 1 and all(before[0][key] == after[0][key] for key in ("mission", "jmsId", "payloadSha256")),
            "Pending command identity/bytes changed")
    established = [r for r in rows if r["event"] == "CLIENT_ESTABLISHED"]
    require(len(established) == 1 and any(r["event"] == "CLIENT_FAILOVER" and r["type"] == "FAILOVER_COMPLETED"
            and r["connectionId"] == established[0]["connectionId"] for r in rows), "Missing automatic reconnect")
    required = {"CLIENT_ESTABLISHED", "PENDING_BEFORE_FAILURE", "PENDING_SURVIVED", "DB_LOCK_HELD",
                "DB_LOCK_RECOVERED", "OUTBOX_REPLAY_RECOVERED", "ALL_SCENARIOS_PASSED"}
    require(required <= {r["event"] for r in rows}, "Missing scenario evidence")
    validate_replays(rows, robot_logs)
    summary = next(r for r in rows if r["event"] == "ALL_SCENARIOS_PASSED")
    for mission in (summary["activeMission"], summary["nextMission"]):
        require(sum("MissionCommand accepted" in line and "mission=" + mission in line
                    for line in robot_logs.splitlines()) == 1, "Expected exactly one execution acceptance per tested mission")
        require(robot_logs.count("Mission " + mission + " completed") == 1, "Mission completion not recorded exactly once in demonstrated run")
    require(robot_before["Id"] == robot_after["Id"] and robot_after["State"]["Running"] and robot_before["State"]["StartedAt"] == robot_after["State"]["StartedAt"]
            and robot_before["State"]["Pid"] == robot_after["State"]["Pid"]
            and robot_after["RestartCount"] == 0, "Robot process restarted")
    for kind in ("dispatch_outbox", "dispatch_timeout_outbox"):
        require(any(r["event"] == "DB_LOCK_RECOVERED" and r["kind"] == kind for r in rows), "Missing outbox lock recovery")
    kill_time = dt.datetime.fromisoformat(failover["killAt"])
    resumed = [r for r in rows if r["event"] == "TELEMETRY" and r["seq"] == 1 and dt.datetime.fromisoformat(r["at"]) >= kill_time]
    require(resumed, "No telemetry after kill")
    resume_seconds = (dt.datetime.fromisoformat(resumed[0]["at"]) - kill_time).total_seconds()
    require(resume_seconds <= 90, "Telemetry recovery exceeded bound")
    for row in rows:
        if row["event"] == "DB_LOCK_RECOVERED" or row["event"] == "CLIENT_FAILOVER" and row["type"] == "FAILOVER_COMPLETED":
            require((dt.datetime.fromisoformat(row["at"]) - kill_time).total_seconds() <= 90,
                    "Client/outbox recovery exceeded bound")
    return {"verdict": "PASSED", "activationSeconds": failover["activationSeconds"],
            "telemetryResumeSeconds": resume_seconds, "events": rows}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("prepare", "preflight", "observe", "verify"))
    parser.add_argument("--project", required=True)
    parser.add_argument("--evidence", required=True, type=Path)
    parser.add_argument("--paused", action="store_true", help="Supplementary outbox check: primary was manually paused")
    args = parser.parse_args()
    require_session_lock(args.project)
    evidence = args.evidence.resolve()
    require(not evidence.is_relative_to(ROOT), "Evidence outside Git required")
    require(not args.paused or args.action == "preflight", "--paused applies only to preflight")
    if args.action == "prepare":
        require(not evidence.exists(), "New evidence directory required")
        evidence.mkdir(parents=True, mode=0o700)
        (evidence / "project").write_text(args.project)
        prepare(evidence)
        return
    require((evidence / "project").read_text() == args.project, "Evidence project mismatch")
    command_log = evidence / "commands.jsonl"

    def docker(*command, **kwargs):
        return run_command(["docker", *command], command_log, combined=True, **kwargs)

    def inspect(identifier):
        return json.loads(docker("inspect", identifier))[0]

    def state(identifier, deadline=None):
        response = json.loads(docker("exec", identifier, "bash", "-c", MANAGEMENT, deadline=deadline))
        require(response.get("status") == 200, "Broker management read failed")
        return response["value"]

    def save(name, value):
        (evidence / name).write_text(json.dumps(value, indent=2))

    if args.action == "preflight":
        pair = {}
        for service in ("artemis", "artemis-backup"):
            ids = docker("ps", "-aq", "--no-trunc", "--filter", f"label=com.docker.compose.project={args.project}",
                         "--filter", f"label=com.docker.compose.service={service}").split()
            require(len(ids) == 1, "Exactly one existing " + service + " required")
            pair[service] = inspect(ids[0])
        validate_pair(args.project, pair, args.paused)
        primary, backup = (pair[k]["Id"] for k in ("artemis", "artemis-backup"))
        require(pair["artemis"]["HostConfig"]["RestartPolicy"]["Name"] == "no", "Primary restart policy must be no")
        require(all(set(c["NetworkSettings"]["Networks"]) == {args.project + "_default"} for c in pair.values()),
                "Exclusive isolated network required")
        validate_backup_history(docker("logs", "--timestamps", backup))
        previous = evidence / "pair.json"
        if previous.exists():
            validate_continuity(args.project, json.loads(previous.read_text()), pair, args.paused)
        require(not args.paused or previous.exists(), "Unpaused synchronized baseline required first")
        values = {"primary": json.loads((evidence / "synchronized.json").read_text())["primary"] if args.paused else state(primary),
                  "backup": state(backup)}
        validate_replication(values)
        if previous.exists():
            require(values["primary"]["NodeID"] == json.loads((evidence / "synchronized.json").read_text())["primary"]["NodeID"],
                    "Broker node identity changed")
        else:
            save("pair.json", pair)
            save("synchronized.json", values)
        save("before-kill.json" if args.paused else "before-pause.json", values)
        print(json.dumps(values))
        return
    pair = json.loads((evidence / "pair.json").read_text())
    primary, backup = (pair[k]["Id"] for k in ("artemis", "artemis-backup"))
    killed = json.loads((evidence / "primary-killed").read_text())
    kill_at, start = killed["at"], killed["monotonic"]
    require(time.monotonic() >= start, "Invalid kill monotonic timestamp")
    if args.action == "observe":
        after = {}
        def active():
            nonlocal after
            after = state(backup, start + 60)
            return after.get("Active") is True and after.get("Backup") is False
        poll_until(active, start + 60, "backup activation after manual primary kill")
        elapsed = time.monotonic() - start
        require(elapsed < 60 and after["NodeID"] == json.loads((evidence / "synchronized.json").read_text())["primary"]["NodeID"],
                "Backup activation identity/bound failed")
        current = inspect(primary)
        require(current["Id"] == primary and current["State"].get("Running") is False
                and current["State"].get("Paused") is False and current["State"].get("ExitCode") == 137
                and current["RestartCount"] == 0 and current["State"].get("OOMKilled") is False,
                "Primary kill/fencing not confirmed")
        save("failover.json", {"killAt": kill_at, "activationSeconds": elapsed, "backup": after, "primaryState": current["State"]})
        (evidence / "backup-active").write_text(dt.datetime.now(dt.timezone.utc).isoformat())
        print("Backup activation verified; no infrastructure changed")
        return

    def fixture(role):
        detail = inspect(args.project + "-" + role)
        require(detail["Name"] == "/" + args.project + "-" + role
                and detail["Config"]["Labels"].get("io.doserunner.c019.project") == args.project
                and detail["Config"]["Labels"].get("io.doserunner.c019.role") == role, "Fixture identity mismatch")
        return detail

    deadline = start + 210
    def finished():
        return not json.loads(docker("inspect", args.project + "-probe", deadline=deadline))[0]["State"]["Running"]
    poll_until(finished, deadline, "mission/outbox completion")
    client, robot = fixture("probe"), fixture("robot")
    outputs, diagnostics = {}, []
    for name, identifier in (("client.log", client["Id"]), ("robot.log", robot["Id"]),
                             ("primary.log", primary), ("backup.log", backup)):
        try:
            outputs[name] = docker("logs", "--timestamps", identifier)
            (evidence / name).write_text(outputs[name])
        except Exception as error:
            diagnostics.append(name + ": " + str(error))
    save("diagnostic-errors.json", diagnostics)
    require(client["State"]["ExitCode"] == 0, "Probe failed; see combined client.log")
    require(not diagnostics, "Incomplete diagnostic evidence: " + str(diagnostics))
    logs, robot_logs = outputs["client.log"], outputs["robot.log"]
    rows = [json.loads(line.split("C019 ", 1)[1]) for line in logs.splitlines() if "C019 {" in line]
    result = validate_results(rows, robot_logs, json.loads((evidence / "robot-before.json").read_text())[0], robot,
                              json.loads((evidence / "failover.json").read_text()))
    save("replay-acknowledgments.json", validate_replays(rows, robot_logs))
    save("robot-continuity.json", {"Id": robot["Id"], "State": robot["State"], "RestartCount": robot["RestartCount"]})
    save("result.json", result)
    print(json.dumps({k: v for k, v in result.items() if k != "events"}))


if __name__ == "__main__":
    main()
