package tn.rnu.eniso.doserunner.custody.config;

import jakarta.jms.ConnectionFactory;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jms.annotation.EnableJms;
import org.springframework.jms.config.DefaultJmsListenerContainerFactory;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;

@Configuration(proxyBeanMethods = false)
@EnableJms
public class CustodyMessagingConfig {

    public static final String LISTENER_FACTORY = "custodyListenerFactory";

    @Bean
    AvroMessageCodec avroMessageCodec() {
        return AvroMessageCodec.forContracts();
    }

    @Bean(LISTENER_FACTORY)
    DefaultJmsListenerContainerFactory custodyListenerFactory(ConnectionFactory connectionFactory,
            @Value("${custody.messaging.listener-enabled:true}") boolean enabled) {
        var factory = new DefaultJmsListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setSessionTransacted(true);
        factory.setConcurrency("1");
        factory.setAutoStartup(enabled);
        factory.setErrorHandler(error -> LoggerFactory.getLogger(CustodyMessagingConfig.class)
                .warn("Custody event rolled back, the broker redelivers it (DLQ after 3 attempts): {}",
                        error.getMessage()));
        return factory;
    }
}
