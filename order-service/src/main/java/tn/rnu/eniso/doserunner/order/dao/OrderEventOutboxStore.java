package tn.rnu.eniso.doserunner.order.dao;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class OrderEventOutboxStore {

    private final JdbcTemplate jdbc;

    public OrderEventOutboxStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void enqueue(UUID eventId, String eventType, UUID orderId, String traceId, byte[] payload) {
        jdbc.update("""
                INSERT INTO order_event_outbox (event_id, event_type, order_id, trace_id, payload)
                VALUES (?, ?, ?, ?, ?)
                """, eventId, eventType, orderId, traceId, payload);
    }

    public Optional<Pending> lockNext() {
        return jdbc.query("""
                SELECT o.id, o.event_id, o.event_type, o.order_id, o.trace_id, o.payload, o.attempts
                FROM order_event_outbox o
                WHERE o.sent_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM order_event_outbox earlier
                                  WHERE earlier.order_id = o.order_id AND earlier.sent_at IS NULL
                                    AND earlier.id < o.id)
                ORDER BY o.id
                LIMIT 1
                FOR UPDATE SKIP LOCKED
                """, (row, index) -> new Pending(row.getLong("id"), row.getObject("event_id", UUID.class),
                row.getString("event_type"), row.getObject("order_id", UUID.class), row.getString("trace_id"),
                row.getBytes("payload"), row.getInt("attempts"))).stream().findFirst();
    }

    public void markSent(long id) {
        jdbc.update("UPDATE order_event_outbox SET sent_at = CURRENT_TIMESTAMP, last_error = NULL WHERE id = ?", id);
    }

    public void markFailed(long id, String error) {
        String reason = error == null ? "unknown" : error.substring(0, Math.min(error.length(), 500));
        jdbc.update("UPDATE order_event_outbox SET attempts = attempts + 1, last_error = ? WHERE id = ?", reason, id);
    }

    public Backlog backlog() {
        return jdbc.queryForObject("""
                SELECT count(*) AS pending, min(created_at) AS oldest FROM order_event_outbox WHERE sent_at IS NULL
                """, (row, index) -> {
            var oldest = row.getTimestamp("oldest");
            return new Backlog(row.getLong("pending"),
                    oldest == null ? Duration.ZERO : Duration.between(oldest.toInstant(), Instant.now()));
        });
    }

    public record Pending(long id, UUID eventId, String eventType, UUID orderId, String traceId, byte[] payload,
                          int attempts) {
    }

    public record Backlog(long pending, Duration oldestAge) {
    }
}
