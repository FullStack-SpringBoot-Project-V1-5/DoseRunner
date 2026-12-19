package tn.rnu.eniso.doserunner.dispatch.dao;

import java.time.Instant;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ReservationStore {
    private final JdbcTemplate jdbc;
    public ReservationStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public record Hold(UUID order, String robot, byte[] request, byte[] destination, boolean controlled,
                       int eta, Instant expires, boolean consumed) { }
    public Optional<Hold> find(UUID order) {
        return jdbc.query("SELECT * FROM fleet_reservations WHERE order_id = ?", (r, n) ->
            new Hold(order, r.getString("robot_id"), r.getBytes("request"), r.getBytes("destination"),
                r.getBoolean("controlled"), r.getInt("eta_seconds"), r.getTimestamp("expires_at").toInstant(),
                r.getBoolean("consumed")), order).stream().findFirst();
    }
    public List<String> heldByOthers(UUID order, Instant now) {
        return jdbc.queryForList("SELECT robot_id FROM fleet_reservations WHERE order_id <> ? "
            + "AND NOT consumed AND expires_at > ?", String.class, order, Timestamp.from(now));
    }
    public void insert(Hold h) {
        jdbc.update("INSERT INTO fleet_reservations(order_id, robot_id, request, destination, controlled, "
            + "eta_seconds, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?)", h.order(), h.robot(), h.request(),
            h.destination(), h.controlled(), h.eta(), Timestamp.from(h.expires()));
    }
    public void consume(UUID order) {
        jdbc.update("UPDATE fleet_reservations SET consumed = true WHERE order_id = ?", order);
    }

    public boolean blocked(UUID order) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM dispatch_order_outcome "
            + "WHERE decision_id = (SELECT decision_id FROM dispatch_order_outcome WHERE order_id = ? ORDER BY ordinal DESC LIMIT 1) AND outcome <> 'ACCEPTED')", Boolean.class, order));
    }

    public void release(UUID order) {
        jdbc.update("UPDATE fleet_reservations SET expires_at = LEAST(expires_at, CURRENT_TIMESTAMP) "
            + "WHERE order_id = ? AND NOT consumed", order);
    }
}
