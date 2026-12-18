package tn.rnu.eniso.doserunner.order.config;

import jakarta.jms.ConnectionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jms.config.DefaultJmsListenerContainerFactory;
import org.springframework.jms.core.JmsTemplate;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroJmsMessages;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SagaListenerProperties.class)
public class MessagingConfig {

    public static final String EVENTS_JMS_TEMPLATE = "eventsJmsTemplate";
    public static final String SAGA_LISTENER_FACTORY = "sagaListenerFactory";

    private static final Logger log = LoggerFactory.getLogger(MessagingConfig.class);

    @Bean
    public AvroMessageCodec avroMessageCodec() {
        return AvroMessageCodec.forContracts();
    }

    @Bean
    public AvroJmsMessages avroJmsMessages(AvroMessageCodec codec) {
        return new AvroJmsMessages(codec);
    }

    @Bean(SAGA_LISTENER_FACTORY)
    public DefaultJmsListenerContainerFactory sagaListenerFactory(ConnectionFactory connectionFactory,
                                                                  SagaListenerProperties properties) {
        DefaultJmsListenerContainerFactory factory = new DefaultJmsListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setSessionTransacted(true);
        factory.setConcurrency("1");
        factory.setAutoStartup(properties.listenerEnabled());
        factory.setErrorHandler(error -> log.warn("Saga event rolled back, the broker redelivers it: {}",
                error.getMessage()));
        return factory;
    }

    @Bean(EVENTS_JMS_TEMPLATE)
    public JmsTemplate eventsJmsTemplate(ConnectionFactory connectionFactory) {
        JmsTemplate template = new JmsTemplate(connectionFactory);
        template.setPubSubDomain(true);
        template.setExplicitQosEnabled(true);
        template.setDeliveryPersistent(true);
        return template;
    }
}
