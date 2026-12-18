package tn.rnu.eniso.doserunner.dispatch.dao;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DispatchMessageStore {
    private final JdbcTemplate jdbc;
    public DispatchMessageStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    // shortcut: one database lock serializes Week 1 processing/relays, revisit before scaling.
    public void lock() {
        jdbc.queryForObject("SELECT id FROM dispatch_message_lock WHERE id = 1 FOR UPDATE", Integer.class);
    }

    public List<String> eventHashes(UUID eventId) {
        return jdbc.queryForList("SELECT payload_hash FROM dispatch_inbox WHERE event_id = ?", String.class, eventId);
    }

    public void recordEvent(UUID eventId, UUID orderId, String hash) {
        jdbc.update("INSERT INTO dispatch_inbox(event_id, order_id, payload_hash) VALUES (?, ?, ?)", eventId, orderId, hash);
    }

    public boolean hasPublication(UUID missionId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM dispatch_outbox WHERE mission_id = ?)", Boolean.class, missionId));
    }

    public int nextSequence(String robotId) {
        try {
            return jdbc.queryForObject("INSERT INTO dispatch_command_sequence(robot_id, last_value) VALUES (?, 1) "
                + "ON CONFLICT(robot_id) DO UPDATE SET last_value = dispatch_command_sequence.last_value + 1 "
                + "WHERE dispatch_command_sequence.last_value < 2147483647 RETURNING last_value", Integer.class, robotId);
        } catch (org.springframework.dao.EmptyResultDataAccessException exhausted) {
            throw new IllegalStateException("Command sequence exhausted for " + robotId, exhausted);
        }
    }

    public void stage(UUID missionId, UUID orderId, String robotId, int sequence, String traceId, UUID assignmentEventId,
                      byte[] assigned, byte[] command) {
        jdbc.update("INSERT INTO dispatch_outbox(mission_id, order_id, robot_id, command_seq, trace_id, assignment_event_id, "
                + "assigned, command, flow_version, command_state) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 2, 'WAITING')",
                missionId, orderId, robotId, sequence, traceId, assignmentEventId, assigned, command);
    }

    public record Publication(long id, UUID missionId, UUID orderId, String robotId, String traceId,
                              byte[] assigned, byte[] command, String kind) { }

    public List<Publication> nextPending() {
        return jdbc.query("""
                SELECT p.*, CASE WHEN p.assigned_sent_at IS NULL THEN 'assigned' ELSE 'command' END AS kind
                FROM dispatch_outbox p WHERE p.flow_version = 2 AND p.command_state <> 'SUPPRESSED'
                AND (p.assigned_sent_at IS NULL OR (p.sent_at IS NULL AND p.command_state = 'READY'
                    AND EXISTS (SELECT 1 FROM dispatch_order_outcome d WHERE d.order_id = p.order_id
                        AND d.mission_id = p.mission_id AND d.robot_id = p.robot_id
                        AND d.decision_id = p.decision_id AND d.outcome = 'ACCEPTED')))
                ORDER BY p.id LIMIT 1
                """, (r, n) ->
                new Publication(r.getLong("id"), r.getObject("mission_id", UUID.class), r.getObject("order_id", UUID.class),
                        r.getString("robot_id"), r.getString("trace_id"), r.getBytes("assigned"), r.getBytes("command"), r.getString("kind")));
    }

    public void markSent(Publication publication) {
        String column = publication.kind().equals("assigned") ? "assigned_sent_at" : "sent_at";
        jdbc.update("UPDATE dispatch_outbox SET " + column + " = CURRENT_TIMESTAMP WHERE id = ?", publication.id());
    }

    public record Outcome(String outcome, UUID decisionId, UUID causeId, UUID missionId, String robotId, String reason) { }

    public java.util.Optional<Outcome> outcome(UUID orderId) {
        return jdbc.query("SELECT * FROM dispatch_order_outcome WHERE order_id = ?", (r, n) ->
                new Outcome(r.getString("outcome"), r.getObject("decision_id", UUID.class),
                    r.getObject("cause_id", UUID.class), r.getObject("mission_id", UUID.class), r.getString("robot_id"), r.getString("reason")),
                orderId).stream().findFirst();
    }

    public void recordOutcome(UUID orderId, Outcome outcome) {
        jdbc.update("INSERT INTO dispatch_order_outcome(order_id, outcome, decision_id, cause_id, mission_id, robot_id, reason) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)", orderId, outcome.outcome(), outcome.decisionId(), outcome.causeId(),
                outcome.missionId(), outcome.robotId(), outcome.reason());
    }

    public void recordValidation(UUID orderId, String hash) {
        jdbc.update("INSERT INTO dispatch_validation(order_id, payload_hash) VALUES (?, ?) ON CONFLICT DO NOTHING", orderId, hash);
        if (!hash.equals(jdbc.queryForObject("SELECT payload_hash FROM dispatch_validation WHERE order_id = ?", String.class, orderId)))
            throw new IllegalArgumentException("Conflicting validation lifecycle");
    }

    public record Candidate(UUID missionId, String robotId, UUID assignmentEventId, String state) { }

    public java.util.Optional<Candidate> candidate(UUID orderId) {
        var candidates = jdbc.query("SELECT * FROM dispatch_outbox WHERE order_id = ? ORDER BY id", (r, n) ->
            new Candidate(r.getObject("mission_id", UUID.class), r.getString("robot_id"),
                r.getObject("assignment_event_id", UUID.class), r.getString("command_state")), orderId);
        if (candidates.size() > 1) throw new IllegalStateException("Multiple missions require operator reconciliation");
        return candidates.stream().findFirst();
    }

    public void accept(UUID orderId, UUID decisionId) {
        jdbc.update("UPDATE dispatch_outbox SET command_state = 'READY', decision_id = ?, decision_outcome = 'ACCEPTED' "
            + "WHERE order_id = ? AND flow_version = 2 AND command_state = 'WAITING'", decisionId, orderId);
    }

    public void suppress(UUID orderId) {
        jdbc.update("UPDATE dispatch_outbox SET command_state = 'SUPPRESSED' "
            + "WHERE order_id = ? AND flow_version = 2 AND command_state = 'WAITING'", orderId);
    }
}
