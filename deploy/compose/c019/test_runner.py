"""Safety regressions: no Docker calls or resources needed."""
import copy
import os
import fcntl
import json
import importlib.util
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

spec = importlib.util.spec_from_file_location("c019_runner", Path(__file__).with_name("run-c019.py"))
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)


class IsolationTest(unittest.TestCase):
    def setUp(self):
        self.project = "doserunner-c019-test"
        self.pair = {service: {
            "Config": {"Image": "apache/activemq-artemis:2.44.0", "Labels": {
                "com.docker.compose.project": self.project, "com.docker.compose.service": service}},
            "Id": service, "RestartCount": 0,
            "HostConfig": {"RestartPolicy": {"Name": "no"}},
            "State": {"Running": True, "Paused": False, "Restarting": False, "Dead": False, "StartedAt": "initial"},
            "Mounts": [{"Destination": "/var/lib/artemis-instance", "Type": "volume",
                        "Name": self.project + "_" + service}],
        } for service in ("artemis", "artemis-backup")}

    def test_accepts_only_dedicated_pair(self):
        runner.validate_pair(self.project, self.pair)
        for project in ("doserunner", "doserunner-ha", "other-c019-demo"):
            with self.subTest(project=project), self.assertRaises(AssertionError):
                runner.validate_pair(project, self.pair)

    def test_refuses_restart_after_backup_became_authoritative(self):
        runner.validate_backup_history("AMQ221024: synchronized\nAMQ221031: backup announced")
        for activation in ("AMQ221037: backup to become active", "AMQ221007: Server is now active"):
            with self.subTest(activation=activation), self.assertRaisesRegex(AssertionError, "authoritative"):
                runner.validate_backup_history(activation)

    def test_rejects_shared_external_or_ambiguous_storage(self):
        for kind in ("shared", "external", "bind", "duplicate"):
            pair = copy.deepcopy(self.pair)
            mount = pair["artemis-backup"]["Mounts"][0]
            if kind == "shared":
                mount["Name"] = pair["artemis"]["Mounts"][0]["Name"]
            elif kind == "external":
                mount["Name"] = "development-broker-data"
            elif kind == "bind":
                mount["Type"] = "bind"
            else:
                pair["artemis-backup"]["Mounts"].append(dict(mount))
            with self.subTest(kind=kind), self.assertRaises(AssertionError):
                runner.validate_pair(self.project, pair)

    def test_rejects_wrong_owner_role_version_or_paused_pair(self):
        for kind in ("owner", "role", "version", "paused"):
            pair = copy.deepcopy(self.pair)
            broker = pair["artemis"]
            if kind == "owner":
                broker["Config"]["Labels"]["com.docker.compose.project"] = "doserunner"
            elif kind == "role":
                broker["Config"]["Labels"]["com.docker.compose.service"] = "postgres"
            elif kind == "version":
                broker["Config"]["Image"] = "apache/activemq-artemis:latest"
            else:
                broker["State"]["Paused"] = True
            with self.subTest(kind=kind), self.assertRaises(AssertionError):
                runner.validate_pair(self.project, pair)


class PairLifecycleTest(unittest.TestCase):
    setUp = IsolationTest.setUp
    def test_rejects_stopped_unknown_restarting_or_dead_brokers(self):
        for service in self.pair:
            for key, value in (("Running", False), ("Running", None), ("Paused", None),
                               ("Restarting", True), ("Restarting", None), ("Dead", True)):
                pair = copy.deepcopy(self.pair)
                pair[service]["State"][key] = value
                with self.subTest(service=service, key=key, value=value), self.assertRaises(AssertionError):
                    runner.validate_pair(self.project, pair)

    def test_rejects_prior_container_restart(self):
        for service in self.pair:
            pair = copy.deepcopy(self.pair)
            pair[service]["RestartCount"] = 1
            with self.subTest(service=service), self.assertRaises(AssertionError):
                runner.validate_pair(self.project, pair)

    def test_requires_complete_replication_and_unambiguous_roles(self):
        values = {"primary": {"Active": True, "Backup": False, "ReplicaSync": True, "NodeID": "node"},
                  "backup": {"Active": False, "Backup": True, "ReplicaSync": True, "NodeID": "node"}}
        runner.validate_replication(values)
        for broker in values:
            for field in values[broker]:
                for value in (None, not values[broker][field]) if field != "NodeID" else (None, "other-node"):
                    changed = copy.deepcopy(values)
                    changed[broker][field] = value
                    with self.subTest(broker=broker, field=field, value=value), self.assertRaises(AssertionError):
                        runner.validate_replication(changed)

    def test_revalidates_identity_process_config_and_restart_policy(self):
        runner.validate_continuity(self.project, self.pair, copy.deepcopy(self.pair))
        for field in ("Id", "StartedAt", "Config", "RestartPolicy"):
            fresh = copy.deepcopy(self.pair)
            if field == "StartedAt": fresh["artemis"]["State"][field] = "restarted"
            elif field == "Config": fresh["artemis"][field]["changed"] = True
            elif field == "RestartPolicy": fresh["artemis"]["HostConfig"][field]["Name"] = "always"
            else: fresh["artemis"][field] = "replacement"
            with self.subTest(field=field), self.assertRaisesRegex(AssertionError, "changed"):
                runner.validate_continuity(self.project, self.pair, fresh)

    def test_only_intended_primary_pause_is_eligible_before_kill(self):
        paused = copy.deepcopy(self.pair)
        paused["artemis"]["State"]["Paused"] = True
        runner.validate_continuity(self.project, self.pair, paused, primary_paused=True)
        with self.assertRaises(AssertionError):
            runner.validate_continuity(self.project, self.pair, paused)
        paused["artemis-backup"]["State"]["Paused"] = True
        with self.assertRaises(AssertionError):
            runner.validate_continuity(self.project, self.pair, paused, primary_paused=True)



class ReplayEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.rows = [{"event": "ALL_SCENARIOS_PASSED", "activeMission": "mission"}]
        self.logs = ["2026-12-03T00:00:02Z Mission mission completed by R-01 traceId=original"]
        for index, stage in enumerate(("active-before-failure", "active-after-failover", "completed")):
            second = index * 2
            self.rows.append({"event": "REPLAY_COMMITTED", "stage": stage, "mission": "mission", "seq": 1,
                              "robot": "R-01", "trace": stage, "sentAt": f"2026-12-03T00:00:0{second}Z"})
            self.logs.append(f"2026-12-03T00:00:0{second}Z MissionCommand replay acknowledged robot=R-01 "
                             f"mission=mission seq=1 traceId={stage}")

    def test_each_replay_requires_its_own_post_send_acknowledgment(self):
        self.assertEqual(len(runner.validate_replays(self.rows, "\n".join(self.logs))), 3)

    def test_three_earlier_acknowledgments_cannot_replace_missing_final_ack(self):
        logs = self.logs[:-1] + [self.logs[1]] * 2
        self.assertGreaterEqual("\n".join(logs).count("replay acknowledged"), 3)
        with self.assertRaisesRegex(AssertionError, "completed"):
            runner.validate_replays(self.rows, "\n".join(logs))

    def test_wrong_mission_sequence_robot_or_trace_cannot_acknowledge_final_replay(self):
        for old, new in (("mission=mission", "mission=other"), ("seq=1", "seq=2"),
                         ("robot=R-01", "robot=R-02"), ("traceId=completed", "traceId=completed-extra")):
            with self.subTest(field=old), self.assertRaises(AssertionError):
                runner.validate_replays(self.rows, "\n".join(self.logs[:-1] + [self.logs[-1].replace(old, new)]))

    def test_ack_before_send_is_rejected(self):
        self.logs[-1] = self.logs[-1].replace("00:00:04", "00:00:03")
        with self.assertRaisesRegex(AssertionError, "post-replay"):
            runner.validate_replays(self.rows, "\n".join(self.logs))

    def test_completed_replay_before_mission_completion_is_rejected(self):
        self.logs[0] = self.logs[0].replace("00:00:02", "00:00:05")
        with self.assertRaisesRegex(AssertionError, "follow mission completion"):
            runner.validate_replays(self.rows, "\n".join(self.logs))

    def test_active_replay_must_be_acknowledged_while_mission_is_active(self):
        self.logs[2] = self.logs[2].replace("00:00:02", "00:00:03")
        with self.assertRaisesRegex(AssertionError, "after completion"):
            runner.validate_replays(self.rows, "\n".join(self.logs))

    def test_missing_duplicate_stage_or_reused_trace_is_rejected(self):
        for kind in ("missing", "stage", "trace", "mission"):
            rows = copy.deepcopy(self.rows)
            if kind == "missing": rows.pop()
            elif kind == "mission": rows[-1]["mission"] = "other"
            else: rows[-1][kind] = rows[-2][kind]
            with self.subTest(kind=kind), self.assertRaises(AssertionError):
                runner.validate_replays(rows, "\n".join(self.logs))


class CommandAndDeadlineTest(unittest.TestCase):
    def test_saved_logs_include_real_stdout_and_stderr(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            output = runner.run_command([sys.executable, "-c",
                "import sys; print('normal output'); print('java.lang.AssertionError: failed', file=sys.stderr)"],
                root / "commands.jsonl", combined=True)
            (root / "client.log").write_text(output)
            self.assertIn("normal output", output)
            self.assertIn("java.lang.AssertionError: failed", (root / "client.log").read_text())

    def test_poll_rejects_late_success(self):
        with patch.object(runner.time, "monotonic", side_effect=[0, 61]):
            with self.assertRaisesRegex(AssertionError, "Timed out"):
                runner.poll_until(lambda: True, 60, "activation")

    def test_poll_accepts_success_within_deadline(self):
        with patch.object(runner.time, "monotonic", side_effect=[0, 59.9]):
            runner.poll_until(lambda: True, 60, "activation")

    def test_command_timeout_is_recorded_and_propagated(self):
        with tempfile.TemporaryDirectory() as directory, \
                patch.object(runner.subprocess, "run", side_effect=subprocess.TimeoutExpired(["docker", "logs"], 1)):
            log = Path(directory) / "commands.jsonl"
            with self.assertRaises(subprocess.TimeoutExpired):
                runner.run_command(["docker", "logs"], log)
            self.assertIn('"error"', log.read_text())

    def test_expired_poll_does_not_call_predicate(self):
        predicate = Mock(return_value=True)
        with patch.object(runner.time, "monotonic", return_value=60):
            with self.assertRaisesRegex(AssertionError, "Timed out"):
                runner.poll_until(predicate, 60, "activation")
        predicate.assert_not_called()

    def test_poll_sleep_uses_remaining_time_and_checks_auxiliary_work(self):
        for check, times, expected_sleep in ((None, [0, 59.9, 59.9, 60], 0.1),
                                             (Mock(), [0, 59.9, 60.1], None)):
            with self.subTest(check=check), patch.object(runner.time, "monotonic", side_effect=times), \
                    patch.object(runner.time, "sleep") as sleep:
                with self.assertRaisesRegex(AssertionError, "Timed out"):
                    runner.poll_until(lambda: False, 60, "activation", check)
                if expected_sleep is None:
                    sleep.assert_not_called()
                else:
                    self.assertAlmostEqual(sleep.call_args.args[0], expected_sleep)

    def test_subprocess_is_bounded_by_remaining_deadline(self):
        with tempfile.TemporaryDirectory() as directory, \
                patch.object(runner.time, "monotonic", return_value=59.5), \
                patch.object(runner.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, "{}", "")) as run:
            self.assertEqual(runner.run_command(["docker", "inspect"], Path(directory) / "commands.jsonl",
                                               timeout=30, deadline=60), "{}")
            self.assertEqual(run.call_args.kwargs["timeout"], 0.5)
            with self.assertRaisesRegex(AssertionError, "deadline expired"):
                runner.run_command(["docker", "inspect"], Path(directory) / "commands.jsonl", deadline=59)
            self.assertEqual(run.call_count, 1)

    def test_transcript_and_closed_stderr_cannot_mask_subprocess_result(self):
        log = Mock()
        log.open.side_effect = PermissionError("read-only")
        with patch.object(runner.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, "result", "")), \
                patch.object(runner.sys, "stderr") as stderr:
            stderr.write.side_effect = ValueError("closed stream")
            self.assertEqual(runner.run_command(["docker", "inspect"], log), "result")

    def test_transcript_failure_preserves_success_nonzero_and_original_exceptions(self):
        for outcome in (subprocess.CompletedProcess([], 0, "owned-id", ""),
                        subprocess.CompletedProcess([], 7, "", "docker failed"),
                        subprocess.TimeoutExpired(["docker", "start"], 1), OSError("daemon unavailable")):
            with self.subTest(outcome=outcome), tempfile.TemporaryDirectory() as directory:
                log = Mock()
                log.open.side_effect = PermissionError("transcript read-only")
                diagnostics = []
                with patch.object(runner.subprocess, "run", side_effect=outcome if isinstance(outcome, Exception) else None,
                                  return_value=outcome):
                    if isinstance(outcome, Exception):
                        with self.assertRaises(type(outcome)) as raised:
                            runner.run_command(["docker", "inspect"], log, diagnostics=diagnostics)
                        self.assertIs(raised.exception, outcome)
                    elif outcome.returncode:
                        with self.assertRaisesRegex(AssertionError, "docker failed"):
                            runner.run_command(["docker", "inspect"], log, diagnostics=diagnostics)
                        self.assertEqual(runner.run_command(["docker", "inspect"], log, check=False,
                                                           diagnostics=diagnostics), "")
                    else:
                        self.assertEqual(runner.run_command(["docker", "inspect"], log,
                                                           diagnostics=diagnostics), "owned-id")
                self.assertIn("transcript read-only", " ".join(diagnostics))


class ResultEvidenceTest(unittest.TestCase):
    def setUp(self):
        replay = ReplayEvidenceTest()
        replay.setUp()
        self.rows, self.logs = replay.rows, replay.logs
        self.rows[0]["nextMission"] = "next"
        self.rows += [{"event": "PENDING_BEFORE_FAILURE", "mission": "pending", "jmsId": "id", "payloadSha256": "hash"},
                      {"event": "PENDING_SURVIVED", "mission": "pending", "jmsId": "id", "payloadSha256": "hash"},
                      {"event": "CLIENT_ESTABLISHED", "connectionId": "original"},
                      {"event": "CLIENT_FAILOVER", "type": "FAILOVER_COMPLETED", "connectionId": "original", "at": "2026-12-03T00:00:01Z"},
                      {"event": "DB_LOCK_HELD"}, {"event": "OUTBOX_REPLAY_RECOVERED"},
                      {"event": "TELEMETRY", "seq": 1, "at": "2026-12-03T00:00:01Z"}]
        self.rows += [{"event": "DB_LOCK_RECOVERED", "kind": kind, "at": "2026-12-03T00:00:01Z"}
                      for kind in ("dispatch_outbox", "dispatch_timeout_outbox")]
        self.logs += ["MissionCommand accepted mission=mission ", "MissionCommand accepted mission=next ",
                      "Mission next completed"]
        self.robot = {"Id": "robot", "RestartCount": 0, "State": {"Running": True, "StartedAt": "before", "Pid": 123}}
        self.failover = {"killAt": "2026-12-03T00:00:00Z", "activationSeconds": 0.7}

    def validate(self, after=None):
        return runner.validate_results(self.rows, "\n".join(self.logs), self.robot, after or self.robot, self.failover)

    def test_complete_identity_and_recovery_evidence_passes(self):
        self.assertEqual(self.validate()["verdict"], "PASSED")

    def test_changed_pending_command_identity_or_bytes_fails(self):
        for field in ("mission", "jmsId", "payloadSha256"):
            with self.subTest(field=field):
                row = next(r for r in self.rows if r["event"] == "PENDING_SURVIVED")
                original = row[field]
                row[field] = "changed"
                with self.assertRaisesRegex(AssertionError, "Pending command"): self.validate()
                row[field] = original

    def test_reconnect_from_another_connection_cannot_pass(self):
        next(r for r in self.rows if r["event"] == "CLIENT_FAILOVER")["connectionId"] = "replacement"
        with self.assertRaisesRegex(AssertionError, "reconnect"): self.validate()

    def test_restarted_robot_cannot_pass(self):
        after = copy.deepcopy(self.robot)
        after["State"]["Pid"] = 456
        with self.assertRaisesRegex(AssertionError, "restarted"): self.validate(after)

    def test_late_telemetry_or_missing_outbox_recovery_fails(self):
        row = next(r for r in self.rows if r["event"] == "TELEMETRY")
        row["at"] = "2026-12-03T00:01:31Z"
        with self.assertRaisesRegex(AssertionError, "Telemetry recovery"): self.validate()
        row["at"] = "2026-12-03T00:00:01Z"
        self.rows.pop()
        with self.assertRaisesRegex(AssertionError, "outbox lock recovery"): self.validate()


class ManualSessionTest(unittest.TestCase):
    def test_inherited_lock_survives_helper_interrupt_and_blocks_overlap(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(runner, "LOCK_ROOT", Path(directory)):
            project = "doserunner-c019-test"
            with (Path(directory) / (project + ".lock")).open("w+") as lock:
                os.chmod(lock.name, 0o600)
                with patch.dict(os.environ, C019_LOCK_FD=str(lock.fileno())):
                    runner.require_session_lock(project)
                    with self.assertRaises(KeyboardInterrupt):
                        try: raise KeyboardInterrupt()
                        finally: pass
                    code = "import fcntl,sys; f=open(sys.argv[1]); fcntl.flock(f,fcntl.LOCK_EX|fcntl.LOCK_NB)"
                    child = subprocess.run([sys.executable, "-B", "-c", code, lock.name], capture_output=True, timeout=5)
                    self.assertNotEqual(child.returncode, 0)
                with open(lock.name) as second, self.assertRaises(BlockingIOError):
                    fcntl.flock(second, fcntl.LOCK_EX | fcntl.LOCK_NB)
            with open(lock.name) as unlocked:
                fcntl.flock(unlocked, fcntl.LOCK_EX | fcntl.LOCK_NB)

    def test_real_foreground_sigint_cannot_release_shell_session_lock(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(runner, "LOCK_ROOT", Path(directory)):
            project = "doserunner-c019-interrupt"
            with (Path(directory) / (project + ".lock")).open("w+") as lock:
                os.chmod(lock.name, 0o600)
                code = ("import importlib.util,pathlib,time; s=importlib.util.spec_from_file_location('runner',"
                        + repr(str(Path(runner.__file__).resolve())) + ");m=importlib.util.module_from_spec(s);s.loader.exec_module(m);"
                        + "m.LOCK_ROOT=pathlib.Path(" + repr(directory) + ");m.require_session_lock('" + project
                        + "');print('ready',flush=True);time.sleep(30)")
                child = subprocess.Popen([sys.executable, "-B", "-c", code], stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                    text=True, pass_fds=(lock.fileno(),), env=os.environ | {"C019_LOCK_FD": str(lock.fileno())})
                try:
                    self.assertEqual(child.stdout.readline().strip(), "ready")
                    child.send_signal(__import__("signal").SIGINT)
                    child.communicate(timeout=5)
                    self.assertNotEqual(child.returncode, 0)
                    with open(lock.name) as second, self.assertRaises(BlockingIOError):
                        fcntl.flock(second, fcntl.LOCK_EX | fcntl.LOCK_NB)
                finally:
                    if child.poll() is None: child.kill(); child.communicate(timeout=5)

    def test_missing_foreign_or_symlink_lock_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(runner, "LOCK_ROOT", Path(directory)):
            with patch.dict(os.environ, {}, clear=True), self.assertRaises(KeyError):
                runner.require_session_lock("doserunner-c019-test")
            target = Path(directory) / "foreign"
            target.write_text("unchanged")
            path = Path(directory) / "doserunner-c019-test.lock"
            path.symlink_to(target)
            with target.open() as descriptor, patch.dict(os.environ, C019_LOCK_FD=str(descriptor.fileno())), self.assertRaises(AssertionError):
                runner.require_session_lock("doserunner-c019-test")
            self.assertEqual(target.read_text(), "unchanged")

    def test_mutation_and_arbitrary_exec_are_rejected_before_subprocess(self):
        for command in (["docker", verb, "any-id"] for verb in
                        ("start", "restart", "stop", "kill", "pause", "unpause", "run", "create", "rm", "update", "compose", "volume")):
            with self.subTest(command=command), patch.object(runner.subprocess, "run") as child, self.assertRaisesRegex(AssertionError, "forbidden"):
                runner.run_command(command, Mock())
            child.assert_not_called()
        with patch.object(runner.subprocess, "run") as child, self.assertRaises(AssertionError):
            runner.run_command(["docker", "exec", "broker", "bash", "-c", "touch /changed"], Mock())
        child.assert_not_called()

    def test_readiness_failure_and_interrupt_have_no_infrastructure_finalizer(self):
        source = Path(runner.__file__).read_text()
        self.assertNotIn("cleanup_pair", source)
        self.assertNotIn("OwnedContainers", source)
        for error in (AssertionError("replication lost"), KeyboardInterrupt(), PermissionError("evidence denied")):
            with self.subTest(error=type(error).__name__), patch.object(runner, "require_session_lock", side_effect=error), \
                    patch.object(runner, "run_command") as command, \
                    patch.object(sys, "argv", ["verify", "preflight", "--project", "doserunner-c019-test", "--evidence", "/tmp/not-created"]):
                with self.assertRaises(type(error)): runner.main()
                command.assert_not_called()

    def test_rejected_or_interrupted_preflight_never_kills_or_stops_brokers(self):
        for error in (AssertionError("replication lost during setup"), KeyboardInterrupt(),
                      subprocess.TimeoutExpired(["docker", "inspect"], 1), PermissionError("evidence denied")):
            with self.subTest(error=type(error).__name__), tempfile.TemporaryDirectory() as directory:
                evidence = Path(directory)
                (evidence / "project").write_text("doserunner-c019-test")
                calls = []
                def read(command, *args, **kwargs):
                    calls.append(command)
                    if command[1] == "ps": return "original-primary"
                    raise error
                with patch.object(runner, "require_session_lock"), patch.object(runner, "run_command", side_effect=read), \
                        patch.object(sys, "argv", ["verify", "preflight", "--project", "doserunner-c019-test", "--evidence", directory]):
                    with self.assertRaises(type(error)): runner.main()
                self.assertEqual([c[1] for c in calls], ["ps", "inspect"])

    def test_log_timeout_keeps_assertion_stderr_and_collects_remaining_logs(self):
        with tempfile.TemporaryDirectory() as directory:
            evidence, project = Path(directory), "doserunner-c019-test"
            (evidence / "project").write_text(project)
            (evidence / "pair.json").write_text(json.dumps({"artemis": {"Id": "primary"}, "artemis-backup": {"Id": "backup"}}))
            (evidence / "primary-killed").write_text(json.dumps({"at": "2026-12-03T00:00:00Z", "monotonic": 0}))
            calls = []
            def command(argv, *args, **kwargs):
                calls.append(argv)
                if argv[1] == "inspect":
                    role = argv[-1].rsplit("-", 1)[-1]
                    return json.dumps([{"Id": role, "Name": "/" + project + "-" + role,
                        "State": {"Running": role != "probe", "ExitCode": 1}, "Config": {"Labels": {
                        "io.doserunner.c019.project": project, "io.doserunner.c019.role": role}}}])
                self.assertEqual(argv[1], "logs")
                self.assertTrue(kwargs["combined"])
                if argv[-1] == "primary": raise subprocess.TimeoutExpired(argv, 1)
                return "normal stdout\nJVM AssertionError on stderr"
            with patch.object(runner, "require_session_lock"), patch.object(runner.time, "monotonic", return_value=1), \
                    patch.object(runner, "run_command", side_effect=command), \
                    patch.object(sys, "argv", ["verify", "verify", "--project", project, "--evidence", directory]), \
                    self.assertRaisesRegex(AssertionError, "Probe failed"):
                runner.main()
            self.assertIn("JVM AssertionError", (evidence / "client.log").read_text())
            self.assertTrue((evidence / "backup.log").exists())
            self.assertIn("primary.log", (evidence / "diagnostic-errors.json").read_text())
            self.assertFalse(any(c[1] not in ("inspect", "logs") for c in calls))

    def test_management_exec_is_read_only_and_stderr_is_preserved(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(runner.subprocess, "run",
                return_value=subprocess.CompletedProcess([], 0, "output\nAssertionError on stderr", None)) as child:
            output = runner.run_command(["docker", "exec", "broker", "bash", "-c", runner.MANAGEMENT],
                                        Path(directory) / "commands.jsonl", combined=True)
            self.assertIn("AssertionError", output)
            self.assertEqual(child.call_args.kwargs["stderr"], subprocess.STDOUT)


if __name__ == "__main__":
    unittest.main()
