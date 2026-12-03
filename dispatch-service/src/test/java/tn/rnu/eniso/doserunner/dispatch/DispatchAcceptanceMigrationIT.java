package tn.rnu.eniso.doserunner.dispatch;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecision;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecisionOutcome;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.dispatch.dao.DispatchMessageStore;
import tn.rnu.eniso.doserunner.dispatch.facade.DispatchDecisionFacade;
import static org.assertj.core.api.Assertions.*;

@Testcontainers
class DispatchAcceptanceMigrationIT {
    @Container static final PostgreSQLContainer DB = new PostgreSQLContainer("postgres:16.16");

    @Test void pendingAndSentLegacyRowsRetainBytesAndCannotBeAutomaticallyPublishedOrReleased() {
        var dataSource = new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        Flyway.configure().dataSource(dataSource).target("3").load().migrate();
        UUID order = UUID.randomUUID(), mission = UUID.randomUUID();
        jdbc.update("INSERT INTO missions(id,order_id,robot_id,status) VALUES (?,?,'R-01','ASSIGNED')", mission, order);
        jdbc.update("INSERT INTO dispatch_outbox(mission_id,order_id,robot_id,command_seq,trace_id,assigned,command) "
            + "VALUES (?,?,'R-01',1,'legacy',?,?)", mission, order, new byte[]{1,2}, new byte[]{3,4});
        UUID sentMission = UUID.randomUUID(), sentOrder = UUID.randomUUID();
        jdbc.update("INSERT INTO missions(id,order_id,robot_id,status) VALUES (?,?,'R-02','ASSIGNED')", sentMission, sentOrder);
        jdbc.update("INSERT INTO dispatch_outbox(mission_id,order_id,robot_id,command_seq,trace_id,assigned,command,sent_at) "
            + "VALUES (?,?,'R-02',1,'legacy-sent',?,?,CURRENT_TIMESTAMP)", sentMission, sentOrder, new byte[]{5,6}, new byte[]{7,8});
        jdbc.update("UPDATE robots SET status='BUSY' WHERE id='R-01'");
        Flyway.configure().dataSource(dataSource).load().migrate();
        var store = new DispatchMessageStore(jdbc);
        assertThat(store.nextPending()).isEmpty();
        assertThat(jdbc.queryForList("SELECT command_state FROM dispatch_outbox ORDER BY id", String.class))
            .containsExactly("LEGACY_RECONCILE", "LEGACY_RECONCILE");
        assertThat(jdbc.queryForList("SELECT assigned_sent_at IS NOT NULL FROM dispatch_outbox ORDER BY id", Boolean.class))
            .containsExactly(false, true);
        assertThat(jdbc.queryForObject("SELECT command FROM dispatch_outbox WHERE order_id = ?", byte[].class, order)).containsExactly(3,4);
        var codec = AvroMessageCodec.forContracts();
        var decision = DispatchDecision.newBuilder().setEventId(UUID.randomUUID().toString())
            .setOrderId(order.toString()).setOccurredAt(java.time.Instant.EPOCH)
            .setCausationEventId(UUID.randomUUID().toString()).setOutcome(DispatchDecisionOutcome.TIMED_OUT)
            .setReason("DISPATCH_TIMEOUT").build();
        var dispatch = org.mockito.Mockito.mock(tn.rnu.eniso.doserunner.dispatch.facade.DispatchFacade.class);
        assertThatThrownBy(() -> new DispatchDecisionFacade(store, dispatch, codec).process(decision))
            .hasMessageContaining("Legacy mission requires operator reconciliation");
        org.mockito.Mockito.verifyNoInteractions(dispatch);
        assertThat(jdbc.queryForObject("SELECT status FROM robots WHERE id='R-01'", String.class)).isEqualTo("BUSY");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_order_outcome", Integer.class)).isZero();
    }
}
