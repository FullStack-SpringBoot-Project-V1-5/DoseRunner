package tn.rnu.eniso.doserunner.dispatch.config;

import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.slf4j.LoggerFactory;
import tn.rnu.eniso.doserunner.dispatch.facade.MissionAbortFacade;

@Component
@ConditionalOnProperty(name = "dispatch.messaging.relay-enabled", havingValue = "true", matchIfMissing = true)
public class RecoverySchedule {
    private final MissionAbortFacade recovery;
    public RecoverySchedule(MissionAbortFacade recovery) { this.recovery = recovery; }
    @Scheduled(fixedDelayString = "${dispatch.messaging.relay-delay-ms:1000}")
    public void recover() {
        try { recovery.recoverNext(); }
        catch (RuntimeException error) { LoggerFactory.getLogger(RecoverySchedule.class).error("Recovery retained for retry", error); }
    }
}
