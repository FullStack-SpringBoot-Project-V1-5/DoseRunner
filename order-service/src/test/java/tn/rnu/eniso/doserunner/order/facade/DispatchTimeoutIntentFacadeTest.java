package tn.rnu.eniso.doserunner.order.facade;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import tn.rnu.eniso.doserunner.commons.trace.TraceHeaders;
import tn.rnu.eniso.doserunner.contracts.events.DispatchTimedOut;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.order.dao.DispatchTimeoutStore;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DispatchTimeoutIntentFacadeTest {
    private final DispatchTimeoutStore store = mock(DispatchTimeoutStore.class);
    private final AvroMessageCodec codec = AvroMessageCodec.forContracts();
    private final DispatchTimeoutIntentFacade facade = new DispatchTimeoutIntentFacade(store, codec, Duration.ofSeconds(120));
    private final Instant validation = Instant.parse("2026-11-30T12:00:00.123456Z");

    @AfterEach
    void clearTrace() { MDC.clear(); }

    @Test
    void recordsContractBytesAtTheWireValidationTimestampPlus120Seconds() {
        when(store.record(any(), anyInt(), any(), any(), any(), anyString(), any())).thenReturn(true);
        UUID orderId = UUID.randomUUID();
        MDC.put(TraceHeaders.MDC_TRACE_ID, "trace-timeout");
        facade.record(orderId, validation);

        var id = ArgumentCaptor.forClass(UUID.class);
        var body = ArgumentCaptor.forClass(byte[].class);
        Instant start = Instant.parse("2026-11-30T12:00:00.123Z");
        verify(store).record(eq(orderId), eq(0), id.capture(), eq(start), eq(start.plusSeconds(120)),
                eq("trace-timeout"), body.capture());
        DispatchTimedOut event = codec.decode(body.getValue(), DispatchTimedOut.class);
        assertThat(event.getEventId()).isEqualTo(id.getValue().toString());
        assertThat(event.getOrderId()).isEqualTo(orderId.toString());
        assertThat(event.getOccurredAt()).isEqualTo(start.plusSeconds(120));
    }

    @Test
    void generatesACorrelationIdWhenNoRequestTraceExists() {
        when(store.record(any(), anyInt(), any(), any(), any(), anyString(), any())).thenReturn(true);
        facade.record(UUID.randomUUID(), validation);
        var trace = ArgumentCaptor.forClass(String.class);
        verify(store).record(any(), anyInt(), any(), any(), any(), trace.capture(), any());
        assertThat(UUID.fromString(trace.getValue())).isNotNull();
    }

    @Test
    void rejectsAnotherValidationLifecycleForTheSameOrder() {
        assertThatThrownBy(() -> facade.record(UUID.randomUUID(), validation))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Conflicting timeout of attempt 0");
    }

    @Test
    void aReplacementAttemptGetsItsOwnTimeoutAFullDelayAfterTheAbort() {
        when(store.record(any(), anyInt(), any(), any(), any(), anyString(), any())).thenReturn(true);
        UUID orderId = UUID.randomUUID();
        Instant abort = Instant.parse("2026-12-18T09:30:00.456Z");

        facade.recordReplacement(orderId, 2, abort);

        var id = ArgumentCaptor.forClass(UUID.class);
        var body = ArgumentCaptor.forClass(byte[].class);
        verify(store).record(eq(orderId), eq(2), id.capture(), eq(abort), eq(abort.plusSeconds(120)), anyString(),
                body.capture());
        DispatchTimedOut event = codec.decode(body.getValue(), DispatchTimedOut.class);
        assertThat(event.getEventId()).isEqualTo(id.getValue().toString());
        assertThat(event.getOccurredAt()).isEqualTo(abort.plusSeconds(120));
        assertThatThrownBy(() -> facade.recordReplacement(orderId, 0, abort))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInvalidDelaysAndNullInput() {
        for (Duration delay : new Duration[]{Duration.ZERO, Duration.ofMillis(-1), Duration.ofNanos(1)}) {
            assertThatThrownBy(() -> new DispatchTimeoutIntentFacade(store, codec, delay))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> facade.record(null, validation)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> facade.record(UUID.randomUUID(), null)).isInstanceOf(NullPointerException.class);
        verifyNoInteractions(store);
    }

    @Test
    void productionSpringDefaultIsExactly120Seconds() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withInitializer(context -> context.getBeanFactory().setConversionService(
                        org.springframework.boot.convert.ApplicationConversionService.getSharedInstance()))
                .withBean(DispatchTimeoutStore.class, () -> store)
                .withBean(AvroMessageCodec.class, () -> codec)
                .withUserConfiguration(DispatchTimeoutIntentFacade.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    when(store.record(any(), anyInt(), any(), any(), any(), anyString(), any())).thenReturn(true);
                    context.getBean(DispatchTimeoutIntentFacade.class).record(UUID.randomUUID(), validation);
                    var start = ArgumentCaptor.forClass(Instant.class);
                    var deadline = ArgumentCaptor.forClass(Instant.class);
                    verify(store).record(any(), eq(0), any(), start.capture(), deadline.capture(), anyString(), any());
                    assertThat(Duration.between(start.getValue(), deadline.getValue())).isEqualTo(Duration.ofSeconds(120));
                });
    }
}
