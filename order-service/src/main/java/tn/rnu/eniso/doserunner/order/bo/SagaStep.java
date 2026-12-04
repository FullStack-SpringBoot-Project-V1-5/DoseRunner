package tn.rnu.eniso.doserunner.order.bo;

public record SagaStep(boolean applied, StockEffect stockEffect, String ignoredBecause) {

    static SagaStep applied(StockEffect stockEffect) {
        return new SagaStep(true, stockEffect, null);
    }

    static SagaStep ignored(String reason) {
        return new SagaStep(false, StockEffect.NONE, reason);
    }
}
