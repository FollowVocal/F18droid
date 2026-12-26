# Synthetic Exclave Runtime

This C++20 host fixture runs without a Guest. Its objects, IDs, errors and protocol are defined here. It implements no Apple service, entitlement, kernel trap or hardware guarantee.

Run from the repository root:

```sh
tests/host/exclave/run.sh /tmp/f18-exclave-host none
tests/host/exclave/run.sh /tmp/f18-exclave-host undefined
tests/host/exclave/run.sh /tmp/f18-exclave-host thread
ASAN_OPTIONS=detect_leaks=0 tests/host/exclave/run.sh /tmp/f18-exclave-host address
```

The optional third argument is the historical FIX-04.1 log. Mode `none` produces an executable usable with `leaks -atExit --` on macOS. Select a host compiler with `CXX`. No Android or production build target references this module.

## Object model

A Context is a fixture-managed isolation boundary. Issue an Actor with `create_task` before working with objects. The Actor identifies a context and task, and the fixture validates that association on each call. Handles are in-process identifiers and the caller is trusted with the Actors it holds. The fixture is not a process or security sandbox. Each Runtime receives its own generation; object IDs are monotonically allocated and never reused inside that generation. Default quotas bound contexts, object entries, in-flight queries per context and bytes per buffer.

Task-owned Conclaves are created, attached, started, stopped, detached and released. Start/stop are bounded local transitions. A failed start records the error and leaves service publication disabled. Registry entries are in an exact `(domain, name)` key space inside a Context. Both names use `test.exclaves.*`. Live tasks in a Context may look up a named domain; the domain is a namespace key. Ownership controls mutation, and a lookup yields a task-owned reference. Only the service owner can unregister. Revocation closes associated endpoints and invalidates the service for new work. Outstanding references can still be released.

Endpoint creation, binding, activation, closing and release are explicit steps. The built-in fixture handler returns PONG, reports current runtime state or echoes the received bytes. The host protocol uses a 32-byte little-endian header and at most 480 bytes of payload. It validates magic, version, claimed length, request form and reply correlation. There is no network or dynamic service loading. Optional dispatch delay lets tests exercise a bounded deadline and wakeups on close or revoke. Application errors appear in the reply status; transport failures appear in the outer result.

Buffers are reference-owned vectors with their own test type/alignment constraints. Access checks range and write permission before copying. Each retain issues a distinct reference token. Notifications use monotonic sequence numbers, one waiter per subscription and coalesced wakeups. A new subscription observes only subsequent signals. Only the notification owner can signal or destroy it. In the same Context, another task holding its handle can subscribe. Task/context exit invalidates associated resources and wakes pending calls. Callers must keep the Runtime alive until their threads have joined.

The historical failure matcher is an offline classifier over observed values. It has no role in the synthetic wire protocol or production error mapping.
