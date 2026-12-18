package tn.rnu.eniso.doserunner.dispatch.dao;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;

public interface MissionRepository extends JpaRepository<Mission, UUID> {
    @EntityGraph(attributePaths = "robot")
    List<Mission> findByStatusOrderByIdAsc(MissionStatus status);

    List<Mission> findByOrderId(UUID orderId);

    interface OutstandingCount {
        String getRobotId();
        long getAssignedCount();
    }

    @Query(value = """
            SELECT r.id AS "robotId", count(m.id) AS "assignedCount"
            FROM robots r LEFT JOIN missions m ON m.robot_id = r.id AND m.status = 'ASSIGNED'
            GROUP BY r.id
            """, nativeQuery = true)
    List<OutstandingCount> outstandingCounts();
}
