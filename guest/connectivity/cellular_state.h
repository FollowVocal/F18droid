// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <stddef.h>

typedef struct cellular_state {
    char version[16];
    char available[16];
    char permission[16];
    char sim[24];
    char service[24];
    char rat[24];
    char signal[16];
    char roaming[16];
    char operator_name[72];
    char transport[24];
    char internet[16];
    char sim_selection[24];
    char sim_slots[16];
    char updated_ms[24];
    char sequence[24];
} cellular_state_t;

void cellular_state_init(cellular_state_t *out);
/* Returns 0 for a version=1 snapshot, 1 for missing/invalid input. */
int cellular_state_parse(const char *text, size_t length, cellular_state_t *out);
const char *cellular_state_availability(const cellular_state_t *state);