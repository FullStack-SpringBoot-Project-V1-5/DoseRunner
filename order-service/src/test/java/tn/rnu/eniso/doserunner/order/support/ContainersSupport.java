package tn.rnu.eniso.doserunner.order.support;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.testcontainers.activemq.ArtemisContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tn.rnu.eniso.doserunner.testsupport.TestJwtConfiguration;

import java.time.Duration;

@Import(TestJwtConfiguration.class)
public abstract class ContainersSupport {

    private static final String BROKER_CONFIGURATION = "broker.configuration";
    private static final String BROKER_STARTUP = "broker.startup";
    private static final String STARTUP_SCRIPT_IN_CONTAINER = "/opt/doserunner/start-broker.sh";

    @ServiceConnection
    protected static final PostgreSQLContainer POSTGRES = newPostgres();

    @ServiceConnection
    protected static final ArtemisContainer ARTEMIS = newBrokerWithDeployedConfiguration();

    static {
        POSTGRES.start();
        ARTEMIS.start();
    }

    public static PostgreSQLContainer newPostgres() {
        return new PostgreSQLContainer("postgres:16.16");
    }

    public static ArtemisContainer newBrokerWithDeployedConfiguration() {
        ArtemisContainer broker = new ArtemisContainer("apache/activemq-artemis:2.44.0");
        broker.withCopyFileToContainer(MountableFile.forHostPath(requiredPath(BROKER_CONFIGURATION)),
                        "/var/lib/artemis-instance/etc-override/broker.xml")
                .withCopyFileToContainer(MountableFile.forHostPath(requiredPath(BROKER_STARTUP)),
                        STARTUP_SCRIPT_IN_CONTAINER)
                .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/bin/bash", STARTUP_SCRIPT_IN_CONTAINER))
                .withCommand("run")
                .waitingFor(Wait.forLogMessage(".*AMQ221007: Server is now active.*", 1))
                .withStartupTimeout(Duration.ofSeconds(90));
        return broker;
    }

    private static String requiredPath(String systemProperty) {
        String path = System.getProperty(systemProperty);
        if (path == null || path.isBlank()) {
            throw new IllegalStateException("System property " + systemProperty
                    + " is not set: run the tests through Maven (see order-service/pom.xml)");
        }
        return path;
    }
}
