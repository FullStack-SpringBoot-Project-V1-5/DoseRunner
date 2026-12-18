package tn.rnu.eniso.doserunner.order.dao;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public class DispatchRaceStore {

    private final JdbcTemplate jdbc;

    public DispatchRaceStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<DispatchRace> findAll(UUID orderId) {
        return jdbc.query("""
                SELECT order_id, attempt, outcome, cause_event_id, mission_id, robot_id, assignment_fingerprint,
                       assignment_semantic_fingerprint, decision_event_id, decided_at, aborted_by_event_id, aborted_at
                FROM dispatch_race WHERE order_id = ? ORDER BY attempt
                """, (row, index) -> map(row), orderId);
    }

    public void record(DispatchRace race) {
        jdbc.update("""
                INSERT INTO dispatch_race (order_id, attempt, outcome, cause_event_id, mission_id, robot_id,
                                           assignment_fingerprint, assignment_semantic_fingerprint,
                                           decision_event_id, decided_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, race.orderId(), race.attempt(), race.winner().name(), race.causeEventId(), race.missionId(),
                race.robotId(), race.assignmentFingerprint(), race.assignmentSemanticFingerprint(),
                race.decisionEventId(), Timestamp.from(race.decidedAt()));
    }

    public void markAborted(UUID orderId, int attempt, UUID abortEventId, Instant abortedAt) {
        int updated = jdbc.update("""
                UPDATE dispatch_race SET aborted_by_event_id = ?, aborted_at = ?
                WHERE order_id = ? AND attempt = ? AND outcome = 'ACCEPTED' AND aborted_by_event_id IS NULL
                """, abortEventId, Timestamp.from(abortedAt), orderId, attempt);
        if (updated != 1) {
            throw new IllegalStateException("No open accepted attempt " + attempt + " for order " + orderId);
        }
    }

    private static DispatchRace map(ResultSet row) throws SQLException {
        Timestamp abortedAt = row.getTimestamp("aborted_at");
        return new DispatchRace(row.getObject("order_id", UUID.class), row.getInt("attempt"),
                DispatchRace.Winner.valueOf(row.getString("outcome")), row.getObject("cause_event_id", UUID.class),
                row.getString("mission_id"), row.getString("robot_id"), row.getBytes("assignment_fingerprint"),
                row.getBytes("assignment_semantic_fingerprint"), row.getObject("decision_event_id", UUID.class),
                row.getTimestamp("decided_at").toInstant(), row.getObject("aborted_by_event_id", UUID.class),
                abortedAt == null ? null : abortedAt.toInstant());
    }
}
