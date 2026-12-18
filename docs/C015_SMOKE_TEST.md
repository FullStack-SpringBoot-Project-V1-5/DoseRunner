# C015 manual smoke — temporary Avro client

All generated client files and smoke resources are outside the repository. Tested on NixOS with Java 25,
existing C015 packaged JAR, PostgreSQL 16.16 and Artemis 2.44.0. This is a
synthetic producer/client test, not Chbel joint I4. No order-service is started;
C014 timeout scheduling is neither invoked nor changed.

## Prepare a fresh run directory

Run from /home/wassim/DoseRunner with Docker access, Python 3, bash,
NixOS Java 25, cached images and the C015 packaged JAR. Extract the client and
helpers embedded below into a fresh temporary directory; no /tmp files from the
original session are needed. The sources below are documentation fixtures, not
production sources. All generated files stay outside the repository.

```sh
export C015_SMOKE_DIR=$(rtk proxy mktemp -d /tmp/doserunner-c015-smoke-XXXXXX)
rtk proxy python3 - "$C015_SMOKE_DIR" <<'EXTRACT'
from pathlib import Path
import re, sys
text = Path('docs/C015_SMOKE_TEST.md').read_text()
expected = {'FleetSmoke.java', 'control.py', 'client.sh', 'client-logback.xml', 'exercise.py'}
blocks = re.findall(r'<!-- C015_SMOKE_FILE: ([\w.-]+) -->\n```[^\n]*\n(.*?)\n```', text, re.S)
assert {name for name, _ in blocks} == expected and len(blocks) == len(expected)
for name, body in blocks:
    Path(sys.argv[1], name).write_text(body + '\n')
print('Extracted client and helpers to', sys.argv[1])
EXTRACT
```

If the packaged JAR is absent, from the repository root run:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk MAVEN_USER_HOME=/tmp/doserunner-maven ./mvnw -B -ntp -Dmaven.repo.local=/tmp/doserunner-maven/repository -pl dispatch-service -am -DskipTests package
```

The scripts contain the exact Docker and JVM argument arrays. No Maven dependency
resolution is needed: `app` extracts the existing fat JAR's dependency JARs and
compiles FleetSmoke.java with the NixOS Java 25 compiler. gRPC uses the shared
FleetServiceDescriptors and its AvroMarshaller, not grpcurl/Protobuf.

## 1. Start isolated infrastructure

```sh
rtk proxy python3 "$C015_SMOKE_DIR/control.py" infra
```

Expected: two new containers named from the fresh directory, with the label
`doserunner.c015-smoke=<directory-name>`. PostgreSQL and Artemis host ports are
allocated dynamically and bound to 127.0.0.1. Both use new tmpfs storage: no
existing volumes, Compose projects, queues or databases are accessed. The Artemis
tmpfs must be executable and owned by image user UID/GID 1001. Repository broker
configuration/startup script are mounted read-only. Actual state/ports are in
`state.json`; the startup command prints them. Temporary credentials are
fleet/c015-smoke-password for PostgreSQL and c015/c015-smoke-password for Artemis.

## 2. Start dispatch-service and connect

```sh
rtk proxy python3 "$C015_SMOKE_DIR/control.py" app
rtk proxy cat "$C015_SMOKE_DIR/env.sh"
rtk proxy tail -20 "$C015_SMOKE_DIR/dispatch.log"
```

Expected: the actual packaged Spring Boot application starts, migrates only the
new fleet DB through V3, and opens a loopback gRPC port. `app` prints its exact
Java command. REST/web mode is disabled for this smoke; JMS listener and outbox
relay are enabled. `client.sh` loads the assigned gRPC/broker ports from env.sh.
The client wrapper invokes:

```sh
# Informational expansion of client.sh; prefer the wrapper below.
# java -cp "$C015_SMOKE_DIR:$C015_SMOKE_DIR/client-libs/BOOT-INF/lib/*" FleetSmoke ...
```

Choose either the automatic sequence or the manual steps below, once per fresh
run. Running both against the same DB would reuse the fixed synthetic orders.

Automatic equivalent (prints commands, EXPECTED, OBSERVED, PASS and asserts results):

```sh
rtk proxy python3 "$C015_SMOKE_DIR/exercise.py"
```

## 3. GetEta: expected 7 seconds, no state changes

```sh
export C015_A=00000000-0000-0000-0000-000000000001
export C015_B=00000000-0000-0000-0000-000000000002
export C015_C=00000000-0000-0000-0000-000000000003
export C015_D=00000000-0000-0000-0000-000000000004
rtk proxy bash "$C015_SMOKE_DIR/client.sh" eta "$C015_A" 3 4
rtk proxy python3 "$C015_SMOKE_DIR/control.py" sql \
  "SELECT (SELECT count(*) FROM fleet_reservations),(SELECT count(*) FROM missions),(SELECT count(*) FROM dispatch_outbox)"
```

Expected reply: available=true, etaSeconds=7, robot.robotId=R-01; SQL `0|0|0`.
ETA is pharmacy (0,0) to (3,4), one second/grid movement; pickup travel is excluded.
Destination is always Location(WARD, room 1, point); controlled=false for eta.

## 4. Reserve A and inspect PostgreSQL

```sh
rtk proxy bash "$C015_SMOKE_DIR/client.sh" reserve "$C015_A" 3 4 false 120
rtk proxy python3 "$C015_SMOKE_DIR/control.py" sql \
  "SELECT order_id,robot_id,eta_seconds,expires_at,consumed FROM fleet_reservations ORDER BY order_id"
rtk proxy python3 "$C015_SMOKE_DIR/control.py" sql \
  "SELECT (SELECT count(*) FROM missions),(SELECT count(*) FROM dispatch_outbox),(SELECT count(*) FROM robots WHERE status='IDLE')"
```

Expected: reserved=true, R-01, ETA 7, one hold, consumed=false; SQL `0|0|3`.
ReserveRobot creates no mission, BUSY state or command. 120 is the frozen default
hold duration; it is independent of C014's timeout.

## 5. Retry A without renewing expiry

```sh
export C015_BEFORE=$(rtk proxy python3 "$C015_SMOKE_DIR/control.py" sql \
  "SELECT order_id,robot_id,eta_seconds,expires_at,consumed FROM fleet_reservations ORDER BY order_id")
rtk proxy bash "$C015_SMOKE_DIR/client.sh" reserve "$C015_A" 3 4 false 120
export C015_AFTER=$(rtk proxy python3 "$C015_SMOKE_DIR/control.py" sql \
  "SELECT order_id,robot_id,eta_seconds,expires_at,consumed FROM fleet_reservations ORDER BY order_id")
rtk proxy test "$C015_BEFORE" = "$C015_AFTER"
```

Expected: identical reply, one row and byte-for-byte identical printed expiry.
Execute steps 3–8 without pausing longer than A's 120-second hold. If it expires,
use a fresh run; changing holdSeconds on this order deliberately causes conflict.

## 6. Conflicting and competing reservations

```sh
rtk proxy bash "$C015_SMOKE_DIR/client.sh" reserve "$C015_A" 4 4 false 120
rtk proxy bash "$C015_SMOKE_DIR/client.sh" reserve "$C015_A" 3 4 true 120
rtk proxy bash "$C015_SMOKE_DIR/client.sh" reserve "$C015_B" 3 4 false 120
rtk proxy bash "$C015_SMOKE_DIR/client.sh" reserve "$C015_C" 3 4 false 15
rtk proxy bash "$C015_SMOKE_DIR/client.sh" reserve "$C015_D" 3 4 false 120
rtk proxy bash "$C015_SMOKE_DIR/client.sh" eta "$C015_D" 3 4
```

Expected: both A conflicts print FAILED_PRECONDITION; B gets R-02, C gets R-03.
D gets reserved=false/null robot with a no-eligible reason. Its ETA is unavailable
with null ETA/robot. Run the C/D commands together before C's 15 seconds elapse.
The CLI prints returned status errors; exercise.py checks the expected status.
Controlled consistency is not controlled-medication compartment enforcement.

## 7. Expiry without cleanup

```sh
rtk proxy python3 "$C015_SMOKE_DIR/control.py" wait-expiry "$C015_C"
rtk proxy python3 "$C015_SMOKE_DIR/control.py" sql \
  "SELECT consumed,expires_at > clock_timestamp() FROM fleet_reservations WHERE order_id='$C015_C'"
rtk proxy bash "$C015_SMOKE_DIR/client.sh" reserve "$C015_C" 3 4 false 15
rtk proxy bash "$C015_SMOKE_DIR/client.sh" eta "$C015_D" 3 4
rtk proxy bash "$C015_SMOKE_DIR/client.sh" reserve "$C015_D" 3 4 false 120
```

Expected: SQL `f|f` (expired row remains), C retry reserved=false/reason
Reservation expired, D ETA available/R-03, and D reserves R-03. No cleanup,
clock manipulation, database reset or manual fleet update is used. Waiting polls
only this synthetic order against the new PostgreSQL DB, with a 30-second bound.
This shows wall-clock expiry; exact microsecond boundaries belong to FleetGrpcIT.

## 8. Matching OrderValidated consumes A through real Artemis/C005

```sh
rtk proxy bash "$C015_SMOKE_DIR/client.sh" publish "$C015_A"
rtk proxy bash "$C015_SMOKE_DIR/client.sh" messages "$C015_A"
rtk proxy python3 "$C015_SMOKE_DIR/control.py" sql \
  "SELECT h.order_id,h.robot_id,h.consumed,m.status,r.status FROM fleet_reservations h JOIN missions m ON m.order_id=h.order_id JOIN robots r ON r.id=m.robot_id WHERE h.order_id='$C015_A'"
rtk proxy python3 "$C015_SMOKE_DIR/control.py" sql \
  "SELECT (SELECT count(*) FROM dispatch_inbox),(SELECT count(*) FROM missions),(SELECT count(*) FROM dispatch_outbox),(SELECT bool_and(sent_at IS NOT NULL) FROM dispatch_outbox)"
```

Expected: persistent Avro OrderValidated delivered through the real dispatch JMS
listener; hold A consumed=true, one ASSIGNED mission on R-01 and R-01 BUSY.
The messages command consumes/asserts the persistent RobotAssigned/MissionCommand
pair on the isolated broker: same mission/order/robot, ETA 7, 8 path points/7
waypoints, seq=1, traceId=c015-manual-smoke and JMSXGroupID=R-01. Final counts
`1|1|1|t`. Publication is asynchronous; if an immediate SQL read catches the DB
sent marker before commit, repeat that read briefly.

The injected event has a fixed synthetic event UUID and a fresh occurredAt.
Publish it only once per fresh run. This does not demonstrate Chbel's real
publisher/client, order-state transitions, saga cancellation or joint I4.

## Stop only the disposable smoke resources

```sh
rtk proxy python3 "$C015_SMOKE_DIR/control.py" stop
```

This checks app PID arguments and container ownership labels before stopping the
new JVM and only its two containers. Temporary DB/broker contents disappear.
Client sources, logs and observed results remain under /tmp for inspection.
It does not run Compose down, prune, delete volumes or touch development services.
Plaintext is bound to loopback; these are synthetic demo records only.

## Observed run

The original completed run was recorded in /tmp/doserunner-c015-smoke-o1dmjsqa/observed.txt (ephemeral); the reproduction above does not depend on that file. Original
successful ports: PostgreSQL 32774, Artemis 32775, gRPC 49759. Earlier isolated
broker attempts failed because Docker tmpfs was non-executable; the final command
uses exec and the verified Artemis UID/GID 1001. No application fix was needed.

Completed outcome: 20 automatic expected-versus-observed checks passed, plus the
outgoing Avro pair assertions. `observed.txt` contains all commands, replies,
SQL rows, original expiry and generated mission identity. Both disposable
containers and the isolated dispatch JVM have now been stopped. Original running
container IDs/names/images match containers-before.txt and containers-after.txt.
Repository source, frozen contracts, trackers, progress/handoff and Git status
are unchanged. The Repowise lookup maintained its own internal sessions database;
no application or feature status was changed.


## Accepted evidence

Wassim accepted the independent C015 review as APPROVED, zero findings on both
Standards and Specification axes. The real manual run passed all 20 expected/
observed checks plus outgoing Avro pair assertions. Observed ETA was 7 seconds;
A held R-01 without mission/outbox writes, identical retries preserved expiry,
conflicts returned FAILED_PRECONDITION, B/C held R-02/R-03, D was denied until
C expired, and C could not renew. Matching OrderValidated consumed A into one
ASSIGNED mission/BUSY robot, one inbox and one sent outbox. Both Avro messages
matched mission 47f2d9da-f51b-40d9-abe4-943c4cf5f601, order/robot IDs, persistent
mode, trace and command group headers. All disposable resources were stopped;
original running containers were unchanged. This does not establish joint I4.

## Embedded reproducible client and helpers

These are the temporary smoke sources used for the recorded run, with the final
setup guards and verified executable Artemis tmpfs configuration. Extraction is
syntax/byte checked; documentation preservation did not rerun infrastructure.

<!-- C015_SMOKE_FILE: FleetSmoke.java -->
```java
import io.grpc.*;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.ClientCalls;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import tn.rnu.eniso.doserunner.contracts.common.*;
import tn.rnu.eniso.doserunner.contracts.grpc.*;
import tn.rnu.eniso.doserunner.contracts.events.*;
import tn.rnu.eniso.doserunner.contracts.robot.MissionCommand;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import jakarta.jms.*;

public class FleetSmoke {
    static String env(String key) { return System.getenv(key); }
    static final AvroJmsMessages MESSAGES = new AvroJmsMessages(AvroMessageCodec.forContracts());
    static Location destination(String x, String y) {
        return new Location("WARD", "1", new GridPoint(Integer.parseInt(x), Integer.parseInt(y)));
    }
    public static void main(String[] args) throws Exception {
        String command = args[0], order = args[1];
        if (command.equals("publish") || command.equals("messages")) {
            try (var factory = new ActiveMQConnectionFactory(env("SMOKE_BROKER_URL"), "c015", "c015-smoke-password");
                 var connection = factory.createConnection();
                 var session = connection.createSession(command.equals("publish") ? Session.SESSION_TRANSACTED : Session.AUTO_ACKNOWLEDGE)) {
                if (command.equals("publish")) {
                    var event = new OrderValidated("10000000-0000-0000-0000-000000000001", Instant.now(), order,
                        "smoke-pharmacist", destination("3", "4"), false);
                    try (var producer = session.createProducer(session.createTopic(Addresses.EVENTS))) {
                        var message = MESSAGES.toMessage(session, event);
                        message.setStringProperty(MessageHeaders.ORDER_ID, order);
                        message.setStringProperty(MessageHeaders.TRACE_ID, "c015-manual-smoke");
                        message.setJMSCorrelationID("c015-manual-smoke");
                        producer.setDeliveryMode(DeliveryMode.PERSISTENT);
                        producer.send(message); session.commit();
                        System.out.println("PUBLISHED " + event);
                    }
                } else {
                    connection.start();
                    try (var events = session.createConsumer(session.createQueue(Addresses.EVENTS + "::" + Addresses.QUEUE_ORDER_SERVICE),
                             "eventType='RobotAssigned' AND orderId='" + order + "'");
                         var commands = session.createConsumer(session.createQueue(Addresses.ROBOT_COMMANDS), "orderId='" + order + "'")) {
                        var eventMessage = events.receive(15000); var commandMessage = commands.receive(15000);
                        if (eventMessage == null || commandMessage == null) throw new AssertionError("Missing outgoing pair");
                        var assigned = MESSAGES.fromMessage(eventMessage, RobotAssigned.class);
                        var mission = MESSAGES.fromMessage(commandMessage, MissionCommand.class);
                        if (!assigned.getRobotId().equals("R-01") || assigned.getEtaSeconds() != 7
                            || !assigned.getOrderId().equals(order) || !mission.getOrderId().equals(order)
                            || !assigned.getMissionId().equals(mission.getMissionId())
                            || !mission.getRobotId().equals("R-01") || mission.getSeq() != 1
                            || assigned.getPath().size() != 8 || mission.getWaypoints().size() != 7)
                            throw new AssertionError("Incorrect outgoing Avro payload");
                        for (var message : new Message[]{eventMessage, commandMessage}) {
                            if (message.getJMSDeliveryMode() != DeliveryMode.PERSISTENT
                                || !"c015-manual-smoke".equals(message.getStringProperty(MessageHeaders.TRACE_ID)))
                                throw new AssertionError("Incorrect persistence/trace headers");
                        }
                        if (!"R-01".equals(commandMessage.getStringProperty(MessageHeaders.GROUP_ID)))
                            throw new AssertionError("Missing robot message group");
                        System.out.println("RobotAssigned=" + assigned);
                        System.out.println("MissionCommand=" + mission);
                        System.out.println("PASS outgoing pair: matching mission/order/robot, ETA=7, seq=1, persistent, traceId, JMSXGroupID=R-01");
                    }
                }
            }
            return;
        }
        var channel = NettyChannelBuilder.forAddress("127.0.0.1", Integer.parseInt(env("SMOKE_GRPC_PORT")))
            .usePlaintext().build();
        try {
            var ref = new OrderRef(order); var location = destination(args[2], args[3]);
            var options = CallOptions.DEFAULT.withDeadlineAfter(10, TimeUnit.SECONDS);
            if (command.equals("eta")) {
                System.out.println(ClientCalls.blockingUnaryCall(channel, FleetServiceDescriptors.GET_ETA, options,
                    new EtaRequest(ref, location, false)));
            } else if (command.equals("reserve")) {
                System.out.println(ClientCalls.blockingUnaryCall(channel, FleetServiceDescriptors.RESERVE_ROBOT, options,
                    new ReserveRequest(ref, location, Boolean.parseBoolean(args[4]), Integer.parseInt(args[5]))));
            } else throw new IllegalArgumentException("Unknown command");
        } catch (StatusRuntimeException e) {
            System.out.println("gRPC status=" + e.getStatus().getCode() + " description=" + e.getStatus().getDescription());
        } finally { channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); }
    }
}
```

<!-- C015_SMOKE_FILE: control.py -->
```python
import json, os, pathlib, socket, subprocess, sys, time, zipfile
ROOT=pathlib.Path(__file__).resolve().parent
REPO=pathlib.Path('/home/wassim/DoseRunner')
JAVA='/run/current-system/sw/lib/openjdk/bin/java'
STATE=ROOT/'state.json'
def run(*args, **kw): return subprocess.check_output(args,text=True,**kw).strip()
def wait(check, seconds=90):
    deadline=time.monotonic()+seconds
    while time.monotonic()<deadline:
        if check(): return
        time.sleep(.25)
    raise RuntimeError('Timed out waiting for isolated service; see '+str(ROOT/'dispatch.log'))
def sql(s, query):
    return run('docker','exec',s['db'],'psql','-X','-U','fleet','-d','fleet','-At','-v','ON_ERROR_STOP=1','-c',query)
def freeport():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1',0)); return sock.getsockname()[1]
def save(s): STATE.write_text(json.dumps(s,indent=2))
command=sys.argv[1]
if command in ('infra','start'):
    if STATE.exists(): raise SystemExit('This directory already has state. Use a new directory/run or inspect it first.')
    s={'run':ROOT.name,'db':ROOT.name+'-pg','broker':ROOT.name+'-broker'}
    save(s)
    before=run('docker','ps','--format','{{.ID}} {{.Names}} {{.Image}}')
    (ROOT/'containers-before.txt').write_text(before+'\n')
    run('docker','run','--pull=never','--rm','-d','--name',s['db'],'--label','doserunner.c015-smoke='+s['run'],
        '--tmpfs','/var/lib/postgresql/data:rw','-p','127.0.0.1::5432','-e','POSTGRES_DB=fleet',
        '-e','POSTGRES_USER=fleet','-e','POSTGRES_PASSWORD=c015-smoke-password','postgres:16.16')
    wait(lambda: subprocess.run(['docker','exec',s['db'],'pg_isready','-U','fleet','-d','fleet'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode==0)
    s['pgport']=int(run('docker','port',s['db'],'5432/tcp').split(':')[-1]); save(s)
    run('docker','run','--pull=never','-d','--name',s['broker'],'--label','doserunner.c015-smoke='+s['run'],
        '--tmpfs','/var/lib/artemis-instance:rw,exec,mode=1777,uid=1001,gid=1001','-p','127.0.0.1::61616',
        '-e','ARTEMIS_USER=c015','-e','ARTEMIS_PASSWORD=c015-smoke-password','-e','ANONYMOUS_LOGIN=false',
        '-v',str(REPO/'deploy/artemis/broker.xml')+':/var/lib/artemis-instance/etc-override/broker.xml:ro',
        '-v',str(REPO/'deploy/artemis/start-broker.sh')+':/opt/doserunner/start-broker.sh:ro',
        '--entrypoint','/bin/bash','apache/activemq-artemis:2.44.0','/opt/doserunner/start-broker.sh','run')
    wait(lambda: 'AMQ221007: Server is now active' in run('docker','logs',s['broker'],stderr=subprocess.STDOUT))
    s['brokerport']=int(run('docker','port',s['broker'],'61616/tcp').split(':')[-1]); s['grpc']=freeport(); save(s)
if command in ('app','start'):
    s=json.loads(STATE.read_text())
    if s.get('pid') and pathlib.Path('/proc/'+str(s['pid'])+'/cmdline').exists(): raise RuntimeError('Smoke app already has a PID; inspect/stop it first')
    jar=REPO/'dispatch-service/target/dispatch-service-0.1.0-SNAPSHOT.jar'
    with zipfile.ZipFile(jar) as archive:
        for name in archive.namelist():
            if name.startswith('BOOT-INF/lib/') and name.endswith('.jar'): archive.extract(name,ROOT/'client-libs')
    cp=str(ROOT/'client-libs/BOOT-INF/lib/*')
    subprocess.run(['/run/current-system/sw/lib/openjdk/bin/javac','-cp',cp,'-d',str(ROOT),str(ROOT/'FleetSmoke.java')],check=True)
    props=['--spring.main.web-application-type=none', '--spring.datasource.url=jdbc:postgresql://127.0.0.1:'+str(s['pgport'])+'/fleet',
        '--spring.datasource.username=fleet','--spring.datasource.password=c015-smoke-password',
        '--spring.artemis.broker-url=tcp://127.0.0.1:'+str(s['brokerport']),
        '--spring.artemis.user=c015','--spring.artemis.password=c015-smoke-password',
        '--dispatch.grpc.address=127.0.0.1','--dispatch.grpc.port='+str(s['grpc']),
        '--dispatch.grpc.enabled=true','--dispatch.messaging.listener-enabled=true','--dispatch.messaging.relay-enabled=true']
    with open(ROOT/'dispatch.log','w') as log:
        process=subprocess.Popen([JAVA,'-jar',str(jar),*props],cwd=ROOT,stdout=log,stderr=subprocess.STDOUT,start_new_session=True)
    s['pid']=process.pid; save(s)
    def ready():
        if process.poll() is not None: raise RuntimeError('dispatch-service exited; inspect dispatch.log')
        try:
            with socket.create_connection(('127.0.0.1',s['grpc']),timeout=.2): return True
        except OSError: return False
    wait(ready)
    (ROOT/'env.sh').write_text('export SMOKE_GRPC_PORT='+str(s['grpc'])+'\nexport SMOKE_BROKER_URL=tcp://127.0.0.1:'+str(s['brokerport'])+'\n')
    print('STARTED isolated PostgreSQL='+str(s['pgport'])+' Artemis='+str(s['brokerport'])+' gRPC='+str(s['grpc']))
    print('dispatch command: '+ ' '.join([JAVA,'-jar',str(jar),*props]))
elif command=='infra':
    print('STARTED infrastructure: '+str(s))
elif command=='sql':
    print(sql(json.loads(STATE.read_text()),sys.argv[2]))
elif command=='wait-expiry':
    s=json.loads(STATE.read_text()); order=sys.argv[2]
    import uuid
    uuid.UUID(order)
    wait(lambda: sql(s,"SELECT expires_at <= clock_timestamp() FROM fleet_reservations WHERE order_id='"+order+"'")=='t',30)
    print('OBSERVED database clock is at/after original expiry; row retained')
elif command=='stop':
    s=json.loads(STATE.read_text())
    pid=s.get('pid')
    if pid and pathlib.Path('/proc/'+str(pid)+'/cmdline').exists():
        cmdline=pathlib.Path('/proc/'+str(pid)+'/cmdline').read_bytes()
        if ('--dispatch.grpc.port='+str(s['grpc'])).encode() not in cmdline: raise RuntimeError('PID ownership mismatch')
        os.kill(pid,15)
        wait(lambda: not pathlib.Path('/proc/'+str(pid)+'/cmdline').exists() or not pathlib.Path('/proc/'+str(pid)+'/cmdline').read_bytes(),15)
    for key in ['broker','db']:
        name=s[key]
        exists=subprocess.run(['docker','inspect',name],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode==0
        if exists:
            label=run('docker','inspect','--format','{{index .Config.Labels "doserunner.c015-smoke"}}',name)
            if label!=s['run']: raise RuntimeError('Container ownership mismatch')
            print(run('docker','stop',name))
            if key=='broker': print(run('docker','rm',name))
    print('Stopped only this smoke run; temporary logs/client retained.')
else: raise SystemExit('infra | app | start | sql SQL | wait-expiry ORDER | stop')
```

<!-- C015_SMOKE_FILE: client.sh -->
```bash
#!/usr/bin/env bash
set -euo pipefail
SMOKE_DIR=$(cd -- "$(dirname -- "$0")" && pwd)
source "$SMOKE_DIR/env.sh"
exec /run/current-system/sw/lib/openjdk/bin/java -Dlogback.configurationFile="$SMOKE_DIR/client-logback.xml" -cp "$SMOKE_DIR:$SMOKE_DIR/client-libs/BOOT-INF/lib/*" FleetSmoke "$@"
```

<!-- C015_SMOKE_FILE: client-logback.xml -->
```xml
<configuration><appender name="STDERR" class="ch.qos.logback.core.ConsoleAppender"><target>System.err</target><encoder><pattern>%level %logger - %msg%n</pattern></encoder></appender><root level="WARN"><appender-ref ref="STDERR"/></root></configuration>
```

<!-- C015_SMOKE_FILE: exercise.py -->
```python
import json, pathlib, subprocess, sys
ROOT=pathlib.Path(__file__).resolve().parent
A='00000000-0000-0000-0000-000000000001'
B='00000000-0000-0000-0000-000000000002'
C='00000000-0000-0000-0000-000000000003'
D='00000000-0000-0000-0000-000000000004'
def invoke(*args):
    if args[0]=='client': command=['bash',str(ROOT/'client.sh'),*args[1:]]
    else: command=[sys.executable,str(ROOT/'control.py'),*args]
    print('$ '+' '.join(command),flush=True)
    with open(ROOT/'client-stderr.log','a') as err:
        out=subprocess.check_output(command,text=True,stderr=err).strip()
    print('OBSERVED '+out,flush=True)
    return out
def check(label, expected, observed):
    print('EXPECTED '+label+': '+str(expected),flush=True)
    assert observed==expected,(label,expected,observed)
    print('PASS '+label,flush=True)
def client(*args): return json.loads(invoke('client',*args))
print('C015 smoke against isolated containers only',flush=True)
check('initial holds/missions/outbox', '0|0|0', invoke('sql','SELECT (SELECT count(*) FROM fleet_reservations),(SELECT count(*) FROM missions),(SELECT count(*) FROM dispatch_outbox)'))
eta=client('eta',A,'3','4');check('GetEta available/ETA/robot',(True,7,'R-01'),(eta['available'],eta['etaSeconds'],eta['robot']['robotId']))
check('GetEta no writes','0|0|0',invoke('sql','SELECT (SELECT count(*) FROM fleet_reservations),(SELECT count(*) FROM missions),(SELECT count(*) FROM dispatch_outbox)'))
first=client('reserve',A,'3','4','false','120');check('first hold robot','R-01',first['robot']['robotId'])
snapshot=invoke('sql',"SELECT order_id,robot_id,eta_seconds,expires_at,consumed FROM fleet_reservations ORDER BY order_id")
check('reserve creates no mission/outbox and robots stay idle','0|0|3',invoke('sql',"SELECT (SELECT count(*) FROM missions),(SELECT count(*) FROM dispatch_outbox),(SELECT count(*) FROM robots WHERE status='IDLE')"))
check('identical retry reply',first,client('reserve',A,'3','4','false','120'))
check('identical retry DB identity/expiry',snapshot,invoke('sql',"SELECT order_id,robot_id,eta_seconds,expires_at,consumed FROM fleet_reservations ORDER BY order_id"))
conflict=invoke('client','reserve',A,'4','4','false','120');check('destination conflict',True,'status=FAILED_PRECONDITION' in conflict)
conflict=invoke('client','reserve',A,'3','4','true','120');check('controlled conflict',True,'status=FAILED_PRECONDITION' in conflict)
check('competing B gets R-02','R-02',client('reserve',B,'3','4','false','120')['robot']['robotId'])
check('short C hold gets R-03','R-03',client('reserve',C,'3','4','false','15')['robot']['robotId'])
negative=client('reserve',D,'3','4','false','120');check('D denied with fleet held',(False,None),(negative['reserved'],negative['robot']))
eta=client('eta',D,'3','4');check('ETA unavailable while held',(False,None,None),(eta['available'],eta['etaSeconds'],eta['robot']))
invoke('wait-expiry',C)
check('C expiry row retained','f|f',invoke('sql',"SELECT consumed,expires_at > clock_timestamp() FROM fleet_reservations WHERE order_id='"+C+"'"))
check('C retry cannot renew',False,client('reserve',C,'3','4','false','15')['reserved'])
eta=client('eta',D,'3','4');check('expired C releases R-03',(True,'R-03'),(eta['available'],eta['robot']['robotId']))
check('D reserves R-03 after expiry','R-03',client('reserve',D,'3','4','false','120')['robot']['robotId'])
invoke('client','publish',A)
invoke('client','messages',A)
check('C005 consumes A and commits matching mission',A+'|R-01|t|ASSIGNED|BUSY',invoke('sql',"SELECT h.order_id,h.robot_id,h.consumed,m.status,r.status FROM fleet_reservations h JOIN missions m ON m.order_id=h.order_id JOIN robots r ON r.id=m.robot_id WHERE h.order_id='"+A+"'"))
check('one inbox/mission/outbox and outbox sent','1|1|1|t',invoke('sql','SELECT (SELECT count(*) FROM dispatch_inbox),(SELECT count(*) FROM missions),(SELECT count(*) FROM dispatch_outbox),(SELECT bool_and(sent_at IS NOT NULL) FROM dispatch_outbox)'))
print('ALL C015 MANUAL SMOKE CHECKS PASSED',flush=True)
```
