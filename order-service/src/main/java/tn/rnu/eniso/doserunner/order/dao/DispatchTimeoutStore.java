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

    public boolean record(UUID orderId, int attempt, UUID eventId, Instant openedAt, Instant deadline,
                          String traceId, byte[] payload) {
        return jdbc.update("""
                INSERT INTO dispatch_timeout_outbox (order_id, attempt, event_id, validated_at, deadline, trace_id,
                                                     payload)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (order_id, attempt) DO UPDATE SET order_id = EXCLUDED.order_id
                WHERE dispatch_timeout_outbox.validated_at = EXCLUDED.validated_at
                """, orderId, attempt, eventId, Timestamp.from(openedAt), Timestamp.from(deadline), traceId,
                payload) == 1;
    }

    public Optional<Pending> lockNext() {
        return jdbc.query("""
                SELECT order_id, event_id, deadline, trace_id, payload FROM dispatch_timeout_outbox
                WHERE sent_at IS NULL ORDER BY deadline, order_id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new Pending(row.getObject("order_id", UUID.class),
                row.getObject("event_id", UUID.class), row.getTimestamp("deadline").toInstant(),
                row.getString("trace_id"), row.getBytes("payload"))).stream().findFirst();
    }

    public Optional<Intent> intentOf(UUID eventId) {
        return jdbc.query("SELECT order_id, attempt, deadline FROM dispatch_timeout_outbox WHERE event_id = ?",
                (row, index) -> new Intent(row.getObject("order_id", UUID.class), row.getInt("attempt"),
                        row.getTimestamp("deadline").toInstant()), eventId).stream().findFirst();
    }

    public Optional<Integer> currentAttempt(UUID orderId) {
        return Optional.ofNullable(jdbc.queryForObject(
                "SELECT max(attempt) FROM dispatch_timeout_outbox WHERE order_id = ?", Integer.class, orderId));
    }

    public void markSent(UUID eventId) {
        jdbc.update("UPDATE dispatch_timeout_outbox SET sent_at = CURRENT_TIMESTAMP WHERE event_id = ?", eventId);
    }

    public record Pending(UUID orderId, UUID eventId, Instant deadline, String traceId, byte[] payload) { }

    public record Intent(UUID orderId, int attempt, Instant deadline) { }
}
