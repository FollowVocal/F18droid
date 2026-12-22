# R117.1.3.4 22G100 H4 compatibility prototype (MOCK ONLY)

This directory is an isolated offline design prototype. It is **not** linked into
`ikernel`, does not open `/dev/idroid-hci*`, does not access `BluetoothAdapter`,
IOKit services, or guest processes. Every test result is `MOCK_VERIFIED`, never
`DEVICE_VERIFIED`.

Build/run:

```sh
clang++ -std=c++17 -Wall -Wextra -Werror -O2 mock_tests.cpp -o /tmp/r117_1_3_4_mock_tests
/tmp/r117_1_3_4_mock_tests
```
