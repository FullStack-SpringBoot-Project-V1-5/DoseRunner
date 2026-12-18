package tn.rnu.eniso.doserunner.order.dao;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class DispatchDecisionStore {

    private final JdbcTemplate jdbc;

    public DispatchDecisionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(UUID eventId, UUID orderId, UUID causationEventId, String outcome, String traceId,
                       byte[] payload, Instant createdAt) {
        jdbc.update("""
                INSERT INTO dispatch_decision_outbox (event_id, order_id, causation_event_id, outcome, trace_id,
                                                      payload, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, eventId, orderId, causationEventId, outcome, traceId, payload, Timestamp.from(createdAt));
    }

    public Optional<UUID> decisionFor(UUID causationEventId) {
        return jdbc.query("SELECT event_id FROM dispatch_decision_outbox WHERE causation_event_id = ?",
                (row, index) -> row.getObject("event_id", UUID.class), causationEventId).stream().findFirst();
    }

    public void rearm(UUID eventId) {
        jdbc.update("UPDATE dispatch_decision_outbox SET sent_at = NULL WHERE event_id = ?", eventId);
    }

    public Optional<Pending> lockNext() {
        return jdbc.query("""
                SELECT event_id, order_id, outcome, trace_id, payload FROM dispatch_decision_outbox
                WHERE sent_at IS NULL ORDER BY created_at, event_id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new Pending(row.getObject("event_id", UUID.class),
                row.getObject("order_id", UUID.class), row.getString("outcome"), row.getString("trace_id"),
                row.getBytes("payload"))).stream().findFirst();
    }

    public void markSent(UUID eventId) {
        jdbc.update("UPDATE dispatch_decision_outbox SET sent_at = CURRENT_TIMESTAMP WHERE event_id = ?", eventId);
    }

    public record Pending(UUID eventId, UUID orderId, String outcome, String traceId, byte[] payload) {
    }
}
