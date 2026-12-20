# ADR 0004: Avro rather than Protobuf on gRPC

- **Status:** accepted (decision owner: Chbel; written by Mouheb, as planned for week 3).
- **Date:** 2026-12-20
- **Scope:** `FleetService` on dispatch:9090 (`GetEta`, `ReserveRobot`), called by order-service.

## Context
gRPC is the one synchronous call between services: order-service asks dispatch for an ETA while a nurse waits.
Every other exchange is an Artemis message encoded with Avro single-object encoding (`contracts/src/main/avro`).
gRPC is usually used with Protobuf, which would bring a second schema language, a second code generator and a
second compatibility rule into a 4-person project.

## Decision
gRPC carries **Avro**, through our own `MethodDescriptor.Marshaller`:

- `contracts/.../grpc/AvroMarshaller` encodes and decodes with the same `AvroMessageCodec` as the events (magic
  bytes, CRC-64 fingerprint of the writer schema, binary body). Errors become `Status.INTERNAL`, never a silent null.
- `FleetServiceDescriptors` declares the methods by hand (`fleet.FleetService/GetEta`, unary). There is no `.proto`
  file and no protoc plugin.
- Request and reply records live in `grpc/*.avsc` and are frozen at `v0.1-contracts` with the rest of the contract,
  so the `avro-compat` CI job checks them like any event.

## Alternatives considered
**Protobuf (the gRPC default).** Generated stubs, `grpcurl` and reflection work out of the box, and Protobuf's
field numbers make evolution easy. We did not take it because:

- one contract module would hold two schema languages (`.avsc` and `.proto`) with two evolution rules to teach and
  review, and the shared records (`OrderRef`, `RobotRef`, `Location`) would be defined twice;
- the course niche for B is Avro: carrying it on the synchronous path too shows schema-based encoding end to end;
- there are only two unary methods, so writing the descriptors by hand costs a few lines.

**JSON over HTTP (a REST call to dispatch).** Simple to debug, but no schema check at the boundary, larger payloads
and no deadlines or status codes made for RPC. We want gRPC's deadline, which feeds the circuit breaker (ADR 0006).

## Consequences
- **Good:** one schema language, one codec, one compatibility gate for every byte that crosses a service boundary.
- **Accepted:** generic gRPC tools (`grpcurl`, server reflection) cannot decode the payloads. Tests call the service
  through `FleetServiceDescriptors` instead.
- **Accepted:** the stubs are hand-written. A new method means a new descriptor in `FleetServiceDescriptors` and a
  new pair of `.avsc` records.
- **Mesh:** Envoy sees ordinary gRPC (HTTP/2 + `grpc-status`), so retries on `unavailable` and timeouts work as for
  Protobuf (`deploy/istio/doserunner/traffic.yaml`).
