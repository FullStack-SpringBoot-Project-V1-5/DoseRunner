package tn.rnu.eniso.doserunner.dispatch.facade;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.jms.JMSSecurityException;
import java.time.Duration;
import java.time.Instant;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;
import tn.rnu.eniso.doserunner.dispatch.messaging.DlqManagementReader;

@Service
public class DlqBoardFacade {
    private final DlqManagementReader reader;
    private final ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
    private volatile Snapshot snapshot = new Snapshot("Waiting for broker query", null, null);

    public DlqBoardFacade(DlqManagementReader reader) { this.reader = reader; }

    @PostConstruct
    public void start() {
        // Keep broker monitoring off the scheduler used by outbox publication and recovery.
        scheduler.setThreadNamePrefix("dlq-board-");
        scheduler.setAwaitTerminationSeconds(5);
        scheduler.initialize();
        scheduler.scheduleWithFixedDelay(this::refresh, Duration.ofSeconds(2));
    }

    @PreDestroy
    public void stop() { scheduler.shutdown(); }

    public void refresh() {
        try {
            snapshot = new Snapshot("Available", reader.messageCount(), Instant.now());
        } catch (JMSSecurityException denied) {
            snapshot = new Snapshot("Management access denied", null, Instant.now());
        } catch (IllegalStateException rejected) {
            snapshot = new Snapshot("Management request rejected", null, Instant.now());
        } catch (Exception unavailable) {
            snapshot = new Snapshot("Broker or management unavailable", null, Instant.now());
        }
    }

    public Snapshot snapshot() {
        var current = snapshot;
        if (current.checkedAt() != null && current.checkedAt().isBefore(Instant.now().minusSeconds(10))) {
            return new Snapshot("Broker query stale", null, current.checkedAt());
        }
        return current;
    }

    public record Snapshot(String status, Long count, Instant checkedAt) {}
}
