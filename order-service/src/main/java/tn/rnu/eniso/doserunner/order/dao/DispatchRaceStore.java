package tn.rnu.eniso.doserunner.order.dao;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.Optional;
import java.util.UUID;

@Repository
public class DispatchRaceStore {

    private final JdbcTemplate jdbc;

    public DispatchRaceStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<DispatchRace> find(UUID orderId) {
        return jdbc.query("""
                SELECT order_id, outcome, cause_event_id, mission_id, robot_id, assignment_fingerprint,
                       assignment_semantic_fingerprint, decision_event_id, decided_at
                FROM dispatch_race WHERE order_id = ?
                """, (row, index) -> new DispatchRace(row.getObject("order_id", UUID.class),
                DispatchRace.Winner.valueOf(row.getString("outcome")), row.getObject("cause_event_id", UUID.class),
                row.getString("mission_id"), row.getString("robot_id"), row.getBytes("assignment_fingerprint"),
                row.getBytes("assignment_semantic_fingerprint"), row.getObject("decision_event_id", UUID.class),
                row.getTimestamp("decided_at").toInstant()),
                orderId).stream().findFirst();
    }

    public void record(DispatchRace race) {
        jdbc.update("""
                INSERT INTO dispatch_race (order_id, outcome, cause_event_id, mission_id, robot_id,
                                           assignment_fingerprint, assignment_semantic_fingerprint,
                                           decision_event_id, decided_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, race.orderId(), race.winner().name(), race.causeEventId(), race.missionId(), race.robotId(),
                race.assignmentFingerprint(), race.assignmentSemanticFingerprint(), race.decisionEventId(),
                Timestamp.from(race.decidedAt()));
    }
}
