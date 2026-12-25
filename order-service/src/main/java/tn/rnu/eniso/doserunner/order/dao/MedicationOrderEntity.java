package tn.rnu.eniso.doserunner.order.dao;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "medication_order")
public class MedicationOrderEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "patient_ref", length = 64, nullable = false, updatable = false)
    private String patientRef;

    @Column(name = "drug_code", length = 32, nullable = false, updatable = false)
    private String drugCode;

    @Column(name = "qty", nullable = false, updatable = false)
    private int qty;

    @Column(name = "controlled", nullable = false, updatable = false)
    private boolean controlled;

    @Column(name = "ward_code", length = 32, nullable = false, updatable = false)
    private String wardCode;

    @Column(name = "room", length = 16, updatable = false)
    private String room;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 24, nullable = false)
    private OrderStatus status;

    @Column(name = "nurse_id", length = 64, nullable = false, updatable = false)
    private String nurseId;

    @Column(name = "idempotency_key", length = 100, updatable = false)
    private String idempotencyKey;

    @Column(name = "pharmacist_id", length = 64)
    private String pharmacistId;

    @Column(name = "reject_reason", length = 512)
    private String rejectReason;

    @Column(name = "robot_id", length = 64)
    private String robotId;

    @Column(name = "mission_id", length = 64)
    private String missionId;

    @Column(name = "eta_seconds")
    private Integer etaSeconds;

    @Column(name = "delivered_to", length = 64)
    private String deliveredTo;

    @Column(name = "manual_delivery_reason", length = 64)
    private String manualDeliveryReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected MedicationOrderEntity() {
    }

    public MedicationOrderEntity(UUID id, String patientRef, String drugCode, int qty, boolean controlled,
                                 String wardCode, String room, String nurseId, Instant createdAt) {
        this.id = id;
        this.patientRef = patientRef;
        this.drugCode = drugCode;
        this.qty = qty;
        this.controlled = controlled;
        this.wardCode = wardCode;
        this.room = room;
        this.nurseId = nurseId;
        this.status = OrderStatus.PLACED;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }

    public String getPatientRef() {
        return patientRef;
    }

    public String getDrugCode() {
        return drugCode;
    }

    public int getQty() {
        return qty;
    }

    public boolean isControlled() {
        return controlled;
    }

    public String getWardCode() {
        return wardCode;
    }

    public String getRoom() {
        return room;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public void setStatus(OrderStatus status) {
        this.status = status;
    }

    public String getNurseId() {
        return nurseId;
    }

    public String getPharmacistId() {
        return pharmacistId;
    }

    public void setPharmacistId(String pharmacistId) {
        this.pharmacistId = pharmacistId;
    }

    public String getRejectReason() {
        return rejectReason;
    }

    public void setRejectReason(String rejectReason) {
        this.rejectReason = rejectReason;
    }

    public String getRobotId() {
        return robotId;
    }

    public String getMissionId() {
        return missionId;
    }

    public Integer getEtaSeconds() {
        return etaSeconds;
    }

    public void assignMission(String robotId, String missionId, Integer etaSeconds) {
        this.robotId = robotId;
        this.missionId = missionId;
        this.etaSeconds = etaSeconds;
    }

    public void clearMission() {
        assignMission(null, null, null);
    }

    public String getDeliveredTo() {
        return deliveredTo;
    }

    public void setDeliveredTo(String deliveredTo) {
        this.deliveredTo = deliveredTo;
    }

    public String getManualDeliveryReason() {
        return manualDeliveryReason;
    }

    public void setManualDeliveryReason(String manualDeliveryReason) {
        this.manualDeliveryReason = manualDeliveryReason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public Long getVersion() {
        return version;
    }
}
