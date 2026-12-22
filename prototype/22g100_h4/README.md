# R117.1.3.4A 22G100 H4 prototype hardening (MOCK ONLY)

This directory is an isolated offline design prototype. It is **not** linked into
`ikernel`, does not open `/dev/idroid-hci*`, does not access `BluetoothAdapter`,
IOKit services, or guest processes. Every test result is `MOCK_VERIFIED`, never
`DEVICE_VERIFIED`.

R117.1.3.4A changes:
- 22G100 and 24B156 IOKit profiles are separately constructed with per-field
  evidence (`Unknown` / `StaticObserved` / `SourceConfirmed` / `RuntimeVerified`);
  MOCK cannot promote evidence and no unverified service is created.
- 24B156 vendor commands are `UpstreamReferenceMock` only; no `HandledUpstream`,
  no fabricated Command Complete, no simulated success status.
- `MockH4Transport::openEndpoints` requires build profile, experimental gate,
  authorization, policy and Guest generation; revocation/generation changes stop
  the MOCK worker and clear simulated fds; production gate remains independent.
- HCI inventory adds 12 UNKNOWN items (LE Read Buffer Size V2, Periodic Adv List
  Size, Set Host Feature CIS and 9 response-switch-only opcodes) with `nullopt`
  opcodes where unconfirmed.
- BluetoothManager MOCK separates accepted/rejected/no-op and never fakes immediate
  power-off or async callback.

Build/run:

```sh
clang++ -std=c++17 -Wall -Wextra -Werror -O2 mock_tests.cpp -o /tmp/r117_1_3_4a_mock_tests
/tmp/r117_1_3_4a_mock_tests
```

Expected: `SUMMARY total=50 passed=50 failed=0 mode=MOCK_ONLY` (22 original + 28 new).
