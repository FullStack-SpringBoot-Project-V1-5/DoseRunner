package tn.rnu.eniso.doserunner.dispatch;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"dispatch.strategy=v2", "dispatch.grpc.port=0", "dispatch.messaging.relay-enabled=false"})
@DirtiesContext
class LoadAwareMessagingIT extends DispatchMessagingIT { }
