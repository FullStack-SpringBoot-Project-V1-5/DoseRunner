# Q&A preparation (week 3)

Short answers to the questions we expect, each with where to point in the repo. Rotate: each person answers for
another person's service.

### Why not Kafka?
Our needs are broker features in Artemis and application code in Kafka: a 120 s timer per order (scheduled
delivery), per-message retries and a DLQ, duplicate detection for outbox relays, selector filters. Our volume is about
ten events per order, so Kafka's throughput buys nothing. → [ADR 0003](adr/0003-artemis-over-kafka.md),
`deploy/artemis/broker.xml`.

### What happens if Istio and Resilience4j both retry?
They multiply: 3 × 3 = 9 calls to a service that is already failing. We capped it: Resilience4j 2 attempts with a 1 s
deadline, Envoy 1 retry inside that deadline and only on `unavailable,connect-failure,refused-stream,reset`, so at most
4 calls per ETA lookup, then the circuit breaker opens and neither layer calls. The breaker and fallback stay in the
app because only the app can show "ETA unknown". → [ADR 0006](adr/0006-resilience-app-vs-mesh.md),
`deploy/istio/doserunner/traffic.yaml`, `order-service/.../FleetClientConfig.java`.

### Why Avro rather than Protobuf for gRPC?
One schema language for every byte between services: events and gRPC share the codec, the records and the
`avro-compat` CI gate. A hand-written `MethodDescriptor.Marshaller` (`AvroMarshaller`) plugs Avro into gRPC. The cost:
no `grpcurl`/reflection. → [ADR 0004](adr/0004-avro-over-protobuf-for-grpc.md),
`contracts/.../grpc/AvroMarshaller.java`.

### What happens if a MemorySegment escapes its Arena?
After the arena closes, any access throws `IllegalStateException`; from another thread, `WrongThreadException`; past
the end, `IndexOutOfBoundsException`. Java never reads freed memory. What FFM cannot stop is C keeping a raw address,
so no segment leaves `Sodium`/`LibRoute` and libroute keeps no pointer after a call. → `ArenaLifetimeTest`,
[NicheIntegration-ffm §3](NicheIntegration-ffm.md), [ADR 0005](adr/0005-ffm-over-jni.md).

### How does the saga handle a duplicate message?
Delivery is at least once, never exactly once. Each consumer writes the event id into its inbox (`processed_event`) in
the same transaction as the business change and compares a payload fingerprint: a redelivery with the same id and
payload is acknowledged and changes nothing; the same id with a different payload is rejected. Producers also set
`_AMQ_DUPL_ID` so Artemis drops a relay's resend. The first committed decision wins (timeout vs assignment).
→ order-service saga facade and inbox, [ADR 0002](adr/0002-initial-dispatch-acceptance.md).

### Where is your pyramid in the code?
Two pyramids:
- **Layers:** every service is `pres → facade → bo → dao`; controllers and JMS listeners only call facades,
  `@Transactional` only in facades. ArchUnit enforces it on every build: `PyramidArchitectureTest` in identity, order
  and custody, `DispatchArchitectureTest` in dispatch.
- **Tests:** 480 unit (`*Test`, Surefire), 178 integration (`*IT`, Failsafe, Testcontainers with the real
  `broker.xml`), end to end with `week1-gate.sh` and `deploy/istio/verify.sh`. → README "Test pyramid".

### One more each person should be able to answer
- **Mouheb:** why is the JWT checked at the gateway *and* in each service? (defence in depth; the gateway can't see
  the method-level roles, the service can't see traffic that never reached it.)
- **Chbel:** what breaks if someone adds a field without a default? (the `avro-compat` job fails: the
  `demo/breaking-schema` branch shows it.)
- **Gueddes:** how does the v2 strategy get loaded? (`ServiceLoader` finds `dispatch-strategy-v2` on the classpath;
  `DISPATCH_STRATEGY=v2` selects it; the canary sends it 10 % of the traffic.)
- **Chouket:** what does the custody chain prove? (that custody-service recorded each link and nobody changed it
  since; deleting the newest links is not detected, see NicheIntegration-ffm §8.)
