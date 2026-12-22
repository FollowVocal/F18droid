#!/bin/sh
set -eu
cd "$(dirname "$0")"
clang++ -std=c++17 -Wall -Wextra -Werror -O2 mock_tests.cpp -o /tmp/r117_1_3_4_mock_tests
/tmp/r117_1_3_4_mock_tests
