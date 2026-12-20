# ADR 0005: Foreign Function & Memory API rather than JNI

- **Status:** accepted (decision owner: Chouket; written by Gueddes, as planned for week 3).
- **Date:** 2026-12-20
- **Scope:** `commons-native`: `Sodium` (libsodium Ed25519 + BLAKE2b, used by custody-service to sign the ledger)
  and `LibRoute` (our C A* planner, used by dispatch-service when `DISPATCH_ROUTING_PLANNER=native`).

## Context
Two services call native code: custody signs every chain link, and dispatch can plan routes with a C library.
On Java 25 there are two ways to call C: JNI, or the Foreign Function & Memory API (final since Java 22).

## Decision
Use **FFM** only. Each C function is bound once with `Linker.nativeLinker().downcallHandle(...)` and a
`FunctionDescriptor`; memory is allocated in an `Arena` that the calling method opens and closes
(`try (Arena arena = Arena.ofConfined())`). The public API of `Sodium` and `LibRoute` takes and returns Java
types (`byte[]`, records), so no `MemorySegment` leaves `commons-native`. libroute's callback into Java
(the "is this cell blocked?" question) is an FFM upcall stub.

## Alternatives considered
**JNI.** It works on every JVM, but each function needs a C wrapper compiled per platform, the signature is
declared twice (Java `native` method and the generated C header), and a C bug in the wrapper can corrupt the JVM
heap. Upcalls need `JNIEnv` plumbing by hand.

**Pure Java (JCA `Ed25519`).** Java has had Ed25519 since 15, so custody could sign without native code. It would
remove the risk but also the niche: FFM is D's technology in the course, and libroute shows the case the JCA
cannot cover, our own C code with an upcall.

**JNA / JNR.** Reflection-based, slower, and a third-party dependency for what the JDK now does itself.

## Consequences
- **Good:** no C glue for libsodium; signatures are declared in Java next to the call; arenas give bounds-checked
  memory with a known lifetime.
- **Good:** a segment used after its arena closed throws `IllegalStateException` instead of reading freed memory,
  and a confined segment used from another thread throws `WrongThreadException`. `ArenaLifetimeTest` in
  `commons-native` pins both behaviours.
- **Accepted:** `--enable-native-access=ALL-UNNAMED` on the JVM command line, otherwise every downcall warns
  (and will fail in later JDKs).
- **Accepted:** the libraries must be present in the image (`libsodium23`, `libroute.so` from
  `deploy/compose/Dockerfile.native`). `Sodium` fails at startup with a clear message when they are not.
- **Accepted:** `invokeExact` is strict about types; a wrong `FunctionDescriptor` is found by the unit tests, not by
  the compiler.
