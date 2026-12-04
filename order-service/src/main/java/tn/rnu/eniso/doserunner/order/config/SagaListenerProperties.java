package tn.rnu.eniso.doserunner.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("doserunner.order.saga")
public record SagaListenerProperties(@DefaultValue("true") boolean listenerEnabled) {
}
