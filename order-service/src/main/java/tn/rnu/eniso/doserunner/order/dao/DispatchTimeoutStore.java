package tn.rnu.eniso.doserunner.order.dao;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class DispatchTimeoutStore {
    private final JdbcTemplate jdbc;

    public DispatchTimeoutStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean record(UUID orderId, UUID eventId, Instant validatedAt, Instant deadline,
                          String traceId, byte[] payload) {
        // Keep the first identity, trace and bytes; a different validation lifecycle is a conflict.
        return jdbc.update("""
                INSERT INTO dispatch_timeout_outbox (order_id, event_id, validated_at, deadline, trace_id, payload)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (order_id) DO UPDATE SET order_id = EXCLUDED.order_id
                WHERE dispatch_timeout_outbox.validated_at = EXCLUDED.validated_at
                """, orderId, eventId, Timestamp.from(validatedAt), Timestamp.from(deadline), traceId, payload) == 1;
    }

    public Optional<Pending> lockNext() {
        return jdbc.query("""
                SELECT order_id, event_id, deadline, trace_id, payload FROM dispatch_timeout_outbox
                WHERE sent_at IS NULL ORDER BY deadline, order_id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new Pending(row.getObject("order_id", UUID.class),
                row.getObject("event_id", UUID.class), row.getTimestamp("deadline").toInstant(),
                row.getString("trace_id"), row.getBytes("payload"))).stream().findFirst();
    }

    public Optional<Instant> deadlineOf(UUID orderId) {
        return jdbc.query("SELECT deadline FROM dispatch_timeout_outbox WHERE order_id = ?",
                (row, index) -> row.getTimestamp("deadline").toInstant(), orderId).stream().findFirst();
    }

    public Optional<Intent> intentOf(UUID orderId) {
        return jdbc.query("SELECT event_id, deadline FROM dispatch_timeout_outbox WHERE order_id = ?",
                (row, index) -> new Intent(row.getObject("event_id", UUID.class),
                        row.getTimestamp("deadline").toInstant()), orderId).stream().findFirst();
    }

    public void markSent(UUID orderId) {
        jdbc.update("UPDATE dispatch_timeout_outbox SET sent_at = CURRENT_TIMESTAMP WHERE order_id = ?", orderId);
    }

    public record Pending(UUID orderId, UUID eventId, Instant deadline, String traceId, byte[] payload) { }

    public record Intent(UUID eventId, Instant deadline) { }
}
