package tn.rnu.eniso.doserunner.order.dao;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MedicationOrderRepository extends JpaRepository<MedicationOrderEntity, UUID>,
        JpaSpecificationExecutor<MedicationOrderEntity> {

    List<MedicationOrderEntity> findByStatusOrderByCreatedAtAsc(OrderStatus status);

    Optional<MedicationOrderEntity> findByNurseIdAndIdempotencyKey(String nurseId, String idempotencyKey);

    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(:nurseId || '/' || :key, 0))",
            nativeQuery = true)
    Integer lockIdempotencyKey(@Param("nurseId") String nurseId, @Param("key") String key);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from MedicationOrderEntity o where o.id = :id")
    Optional<MedicationOrderEntity> findForUpdate(@Param("id") UUID id);
}
