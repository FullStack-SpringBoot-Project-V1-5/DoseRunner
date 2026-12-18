CREATE TABLE fleet_reservations (
    order_id uuid PRIMARY KEY,
    robot_id varchar(64) NOT NULL REFERENCES robots(id),
    request bytea NOT NULL,
    destination bytea NOT NULL,
    controlled boolean NOT NULL,
    eta_seconds integer NOT NULL CHECK (eta_seconds >= 0),
    expires_at timestamptz NOT NULL,
    consumed boolean NOT NULL DEFAULT false
);
CREATE INDEX fleet_reservations_robot ON fleet_reservations(robot_id);
