// SPDX-License-Identifier: GPL-3.0-or-later

/*
 * Read-only status query for the Guest:
 *   idroid-cellular-status [/private/var/idroid/cellular-state]
 * Prints normalized key=value lines. A missing file prints unavailable fields and
 * exits 1; it never invents SIM, operator, signal or radio technology.
 */
#include "cellular_state.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static char *read_all(const char *path, size_t *out_len) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    if (fseek(f, 0, SEEK_END) != 0) { fclose(f); return NULL; }
    long n = ftell(f);
    if (n < 0 || n > 16384) { fclose(f); return NULL; }
    rewind(f);
    char *buf = (char *)malloc((size_t)n + 1);
    if (!buf) { fclose(f); return NULL; }
    size_t got = fread(buf, 1, (size_t)n, f);
    fclose(f);
    buf[got] = '\0';
    *out_len = got;
    return buf;
}

int main(int argc, char **argv) {
    const char *path = argc > 1 ? argv[1] : "/private/var/idroid/cellular-state";
    cellular_state_t state;
    cellular_state_init(&state);
    size_t length = 0;
    char *text = read_all(path, &length);
    int parsed = text ? cellular_state_parse(text, length, &state) : 1;
    free(text);
    printf("available=%s\n", parsed == 0 ? state.available : "unavailable");
    printf("permission=%s\n", parsed == 0 ? state.permission : "unavailable");
    printf("sim=%s\n", parsed == 0 ? state.sim : "unavailable");
    printf("service=%s\n", parsed == 0 ? state.service : "unavailable");
    printf("rat=%s\n", parsed == 0 ? state.rat : "unavailable");
    printf("signal=%s\n", parsed == 0 ? state.signal : "unavailable");
    printf("roaming=%s\n", parsed == 0 ? state.roaming : "unavailable");
    printf("operator=%s\n", parsed == 0 ? state.operator_name : "unavailable");
    printf("transport=%s\n", parsed == 0 ? state.transport : "unavailable");
    printf("internet=%s\n", parsed == 0 ? state.internet : "unavailable");
    printf("sim_selection=%s\n", parsed == 0 ? state.sim_selection : "unavailable");
    printf("sim_slots=%s\n", parsed == 0 ? state.sim_slots : "unavailable");
    printf("updated_ms=%s\n", parsed == 0 ? state.updated_ms : "unavailable");
    printf("sequence=%s\n", parsed == 0 ? state.sequence : "unavailable");
    return parsed == 0 && strcmp(state.available, "true") == 0 ? 0 : 1;
}