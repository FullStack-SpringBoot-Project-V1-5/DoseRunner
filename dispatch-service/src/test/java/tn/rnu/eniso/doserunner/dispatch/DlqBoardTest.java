package tn.rnu.eniso.doserunner.dispatch;

import jakarta.jms.JMSException;
import jakarta.jms.JMSSecurityException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import tn.rnu.eniso.doserunner.dispatch.facade.DlqBoardFacade;
import tn.rnu.eniso.doserunner.dispatch.facade.FleetBoardFacade;
import tn.rnu.eniso.doserunner.dispatch.messaging.DlqManagementReader;
import tn.rnu.eniso.doserunner.dispatch.pres.FleetBoardController;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DlqBoardTest {
    @Test void rendersEmptyPopulatedDeniedUnavailableAndRecoveredWithoutChangingFleet() throws Exception {
        var reader = mock(DlqManagementReader.class);
        when(reader.messageCount()).thenReturn(0L, 3L)
                .thenThrow(new JMSSecurityException("secret password"))
                .thenThrow(new IllegalStateException("secret broker reply"))
                .thenThrow(new JMSException("secret endpoint"))
                .thenReturn(0L);
        var dlq = new DlqBoardFacade(reader);
        var fleet = mock(FleetBoardFacade.class);
        when(fleet.snapshot()).thenReturn(new FleetBoardFacade.Board(List.of(
                new FleetBoardFacade.RobotRow("R-01", 1, 2, 99, "BUSY")), List.of()));
        var templates = new ClassLoaderTemplateResolver();
        templates.setPrefix("templates/");
        templates.setSuffix(".html");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(templates);
        var views = new ThymeleafViewResolver();
        views.setTemplateEngine(engine);
        var mvc = MockMvcBuilders.standaloneSetup(new FleetBoardController(fleet, dlq))
                .setViewResolvers(views).build();
        for (String expected : List.of("None (queue empty)", "Message count: <strong>3</strong>",
                "Management access denied", "Management request rejected", "Broker or management unavailable",
                "None (queue empty)")) {
            dlq.refresh();
            String html = mvc.perform(get("/ui/fleet")).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(html).contains(expected, "content=\"2\"", "R-01", "99%", "BUSY", "No active missions.")
                    .doesNotContain("secret");
            if (!dlq.snapshot().status().equals("Available")) {
                assertThat(html).contains("Message count: <strong>Unavailable</strong>");
            }
        }
    }

    @Test void stalledPollNeverBlocksSnapshotAndStaleCountsAreHidden() throws Exception {
        var reader = mock(DlqManagementReader.class);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(reader.messageCount()).thenAnswer(call -> {
            entered.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return 9L;
        });
        var dlq = new DlqBoardFacade(reader);
        assertThat(dlq.snapshot().status()).isEqualTo("Waiting for broker query");
        try (var executor = Executors.newSingleThreadExecutor()) {
            var poll = executor.submit(dlq::refresh);
            try {
                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(dlq.snapshot().count()).isNull();
            } finally { release.countDown(); }
            poll.get(2, TimeUnit.SECONDS);
        }
        assertThat(dlq.snapshot().count()).isEqualTo(9L);
        ReflectionTestUtils.setField(dlq, "snapshot", new DlqBoardFacade.Snapshot(
                "Available", 9L, Instant.now().minusSeconds(11)));
        assertThat(dlq.snapshot().count()).isNull();
        assertThat(dlq.snapshot().status()).isEqualTo("Broker query stale");
    }
    @Test void stalledDlqPollDoesNotBlockBusinessSchedulingAndStopsWithContext() throws Exception {
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var businessTicks = new CountDownLatch(3);
        var worker = new AtomicReference<Thread>();
        var reader = mock(DlqManagementReader.class);
        when(reader.messageCount()).thenAnswer(call -> {
            worker.set(Thread.currentThread());
            entered.countDown();
            try { new CountDownLatch(1).await(); }
            catch (InterruptedException shutdown) {
                interrupted.countDown();
                throw shutdown;
            }
            return 0L;
        });
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(DlqManagementReader.class, () -> reader);
            context.registerBean(BusinessTicks.class, () -> new BusinessTicks(entered, businessTicks));
            context.register(SchedulingConfig.class, DlqBoardFacade.class);
            context.refresh();
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(businessTicks.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(context.getBean(DlqBoardFacade.class).snapshot().count()).isNull();
        }
        assertThat(interrupted.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(worker.get().isAlive()).isFalse();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @Import(TaskSchedulingAutoConfiguration.class)
    static class SchedulingConfig {}

    static class BusinessTicks {
        private final CountDownLatch entered;
        private final CountDownLatch ticks;
        BusinessTicks(CountDownLatch entered, CountDownLatch ticks) {
            this.entered = entered;
            this.ticks = ticks;
        }
        @Scheduled(fixedDelay = 25)
        public void tick() {
            if (entered.getCount() == 0) ticks.countDown();
        }
    }

}
