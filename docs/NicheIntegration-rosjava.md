# Niche integration: ROSJava (owner: Knani)

Status on 2026-12-20: **the contract is ready and tested, the ROS node is not delivered.** As the week 3 plan says
("if Knani hasn't delivered by Day 17: robot-sim, and that's it"), the demo uses `robot-sim`, which speaks the same
contract. This page describes what the bridge plugs into, so it can be added without touching any service.

## 1. Why ROSJava
Real hospital robots run ROS. DoseRunner must not care whether a robot is simulated or real: dispatch sends a
`MissionCommand` and reads `RobotTelemetry`, whatever is on the other side. ROSJava lets a Java node join a ROS graph,
so the bridge can translate between Artemis messages and ROS topics in the team's language.

## 2. Where the code is
| Part | Where | State |
|---|---|---|
| Contract records | `contracts/src/main/avro/robot/` (`MissionCommand`, `RobotTelemetry` v1/v2) | frozen at `v0.1-contracts` |
| Java 11 client the bridge uses | `robot-sim/robot-link` (`RobotLink`, `JmsRobotLink`, `contracts-java11`) | API v1 frozen, see `robot-link/API.md` |
| Proof that it runs on Java 11 | `RobotLinkIT`: compiles `Java11Probe` with `--release 11` and runs it in a Java 11 container against a real Artemis | tested in week 2 |
| The ROS node | `ros-bridge/` (separate Gradle build, `ros:noetic` image) | README only |
| The stand-in used by the demo | `robot-sim` | delivered |

ROSJava is ROS 1 only and does not build on Java 25, which is why the bridge is outside the Maven reactor and the
client jar is compiled for Java 11.

## 3. How the bridge is wired (design)
One node, `doserunner_bridge`, per robot id:

```text
Artemis robot.commands ──RobotLink.receive()──► bridge ──geometry_msgs/Twist──► /turtle1/cmd_vel
Artemis robot.telemetry ◄─publishTelemetry()─── bridge ◄──turtlesim/Pose────── /turtle1/pose
```

1. `new JmsRobotLink(factory, robotId, user, password)`: one link per robot, with an exact robot id selector.
2. Loop on `receive(timeout)`. For each `MissionCommand`, drive the turtle along the route's grid points
   (one Twist per segment), then `acknowledge(delivery)`. If the drive fails, `rollback(delivery)` and Artemis
   redelivers (3 attempts, then the DLQ, as for robot-sim).
3. On each `/turtle1/pose`, map the turtle's position to the grid cell (x, y), read the battery from a parameter,
   and `publishTelemetry(...)` with the delivery as context so the `traceId` follows the mission.
4. One caller thread per link (a ROSJava `CancellableLoop`), `close()` on node shutdown.

No service changes: dispatch already consumes telemetry from any producer on `robot.telemetry`, and the Istio
policy on Artemis 61616 (`artemis-clients`) already allows a `ros-bridge` service account if the node ever runs in
the cluster.

## 4. Delivery guarantees
Same as robot-sim: commands are at least once (transacted session, acknowledge after the move), so the bridge must
treat a redelivered command with the same `orderId` as the one it is already executing. Telemetry is fire and forget.

## 5. Running it (when the node exists)
In Compose next to the stack, not in kind (ROS + kind on a laptop is too heavy; decided for week 3):

```text
docker compose -f deploy/compose/docker-compose.yml up -d artemis
docker run --network host ros:noetic roslaunch turtlesim ...   # then the bridge with ARTEMIS_USER / ARTEMIS_PASSWORD
```

## 6. Limits
- ROS 1 only (Noetic, end of life May 2025). A ROS 2 bridge would use `rcljava`, with the same `RobotLink` side.
- The bridge is not part of CI: only the Java 11 client is tested.
- The demo never depends on it.
