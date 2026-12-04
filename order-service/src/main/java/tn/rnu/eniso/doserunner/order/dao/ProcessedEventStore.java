package tn.rnu.eniso.doserunner.order.dao;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

@Repository
public class ProcessedEventStore {

    private final JdbcTemplate jdbc;

    public ProcessedEventStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean markProcessed(UUID eventId, String eventType, UUID orderId, Instant processedAt) {
        return insert(eventId, eventType, orderId, null, processedAt);
    }

    public InboxResult record(UUID eventId, String eventType, UUID orderId, byte[] payloadFingerprint,
                              Instant processedAt) {
        Objects.requireNonNull(payloadFingerprint, "payloadFingerprint");
        if (insert(eventId, eventType, orderId, payloadFingerprint, processedAt)) {
            return InboxResult.FIRST_SEEN;
        }
        return jdbc.queryForObject("""
                SELECT event_type, order_id, payload_fingerprint FROM processed_event WHERE event_id = ?
                """, (row, index) -> compare(row.getString("event_type"), row.getObject("order_id", UUID.class),
                row.getBytes("payload_fingerprint"), eventType, orderId, payloadFingerprint), eventId);
    }

    private boolean insert(UUID eventId, String eventType, UUID orderId, byte[] payloadFingerprint,
                           Instant processedAt) {
        return jdbc.update("""
                INSERT INTO processed_event (event_id, event_type, order_id, processed_at, payload_fingerprint)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (event_id) DO NOTHING
                """, eventId, eventType, orderId, Timestamp.from(processedAt), payloadFingerprint) == 1;
    }

    private static InboxResult compare(String storedType, UUID storedOrder, byte[] storedFingerprint,
                                       String eventType, UUID orderId, byte[] payloadFingerprint) {
        if (!storedType.equals(eventType) || !storedOrder.equals(orderId)) {
            return InboxResult.CONFLICTING_DUPLICATE;
        }
        if (storedFingerprint == null) {
            return InboxResult.UNPROVEN_DUPLICATE;
        }
        return Arrays.equals(storedFingerprint, payloadFingerprint)
                ? InboxResult.EXACT_DUPLICATE
                : InboxResult.CONFLICTING_DUPLICATE;
    }
}
