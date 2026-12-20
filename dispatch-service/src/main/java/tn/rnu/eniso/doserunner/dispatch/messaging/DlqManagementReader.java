package tn.rnu.eniso.doserunner.dispatch.messaging;

import jakarta.annotation.PreDestroy;
import jakarta.jms.JMSException;
import org.apache.activemq.artemis.api.jms.management.JMSManagementHelper;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;

@Component
public class DlqManagementReader {
    private final ActiveMQConnectionFactory factory;
    private final String user;
    private final String password;

    public DlqManagementReader(@Value("${spring.artemis.broker-url}") String url,
            @Value("${spring.artemis.user}") String user,
            @Value("${spring.artemis.password}") String password) {
        this.factory = new ActiveMQConnectionFactory(url);
        // A management read must fail fast instead of inheriting the business client's unlimited retries.
        factory.setInitialConnectAttempts(0);
        factory.setReconnectAttempts(0);
        factory.setCallTimeout(1000);
        factory.setCallFailoverTimeout(1000);
        this.user = user;
        this.password = password;
    }

    public long messageCount() throws Exception {
        try (var connection = factory.createConnection(user, password)) {
            connection.start();
            try (var session = connection.createSession()) {
                var replies = session.createTemporaryQueue();
                try (var consumer = session.createConsumer(replies);
                     var producer = session.createProducer(session.createQueue("activemq.management"))) {
                    var request = session.createMessage();
                    JMSManagementHelper.putAttribute(request, "queue." + Addresses.DLQ, "messageCount");
                    request.setJMSReplyTo(replies);
                    producer.setTimeToLive(1000);
                    producer.send(request);
                    var response = consumer.receive(1000);
                    if (response == null) throw new JMSException("Management response timed out");
                    if (!JMSManagementHelper.hasOperationSucceeded(response)) {
                        throw new IllegalStateException("Management request rejected");
                    }
                    var result = JMSManagementHelper.getResult(response);
                    if (!(result instanceof Number count) || count.longValue() < 0) {
                        throw new IllegalStateException("Invalid management count");
                    }
                    return count.longValue();
                } finally {
                    replies.delete();
                }
            }
        }
    }

    @PreDestroy
    public void close() { factory.close(); }
}
