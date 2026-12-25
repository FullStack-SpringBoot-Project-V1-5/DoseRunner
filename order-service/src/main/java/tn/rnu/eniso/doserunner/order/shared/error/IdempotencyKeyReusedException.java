package tn.rnu.eniso.doserunner.order.shared.error;

public class IdempotencyKeyReusedException extends OrderServiceException {

    public IdempotencyKeyReusedException(String key) {
        super(ErrorKind.CONFLICT, "Idempotency-Key " + key + " was already used for a different order");
    }
}
