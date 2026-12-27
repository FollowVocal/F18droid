// SPDX-License-Identifier: GPL-3.0-or-later

/*
 * Guest-side read-only consumer for the cellular state snapshot published by
 * Android (Host CellularLink) at /private/var/idroid/cellular-state.
 *
 * This is the stable file-based IPC contract. It deliberately does not touch
 * SpringBoard or any radio/SIM/eSIM state; a future Settings/status UI can read
 * these parsed fields. Missing, malformed or unavailable values stay unavailable.
 */
#include "cellular_state.h"

#include <stdio.h>
#include <string.h>
#include <ctype.h>

static void copy_value(char *dst, size_t cap, const char *src, size_t len) {
    if (cap == 0) return;
    while (len > 0 && (src[len - 1] == '\r' || src[len - 1] == '\n' || isspace((unsigned char)src[len - 1])))
        len--;
    size_t n = len < cap - 1 ? len : cap - 1;
    memcpy(dst, src, n);
    dst[n] = '\0';
    if (n == 0 || strcmp(dst, "unavailable") == 0) {
        if (strcmp(dst, "unavailable") != 0) snprintf(dst, cap, "unavailable");
    }
}

void cellular_state_init(cellular_state_t *out) {
    if (!out) return;
    memset(out, 0, sizeof(*out));
    snprintf(out->version, sizeof(out->version), "unavailable");
    snprintf(out->available, sizeof(out->available), "unavailable");
    snprintf(out->permission, sizeof(out->permission), "unavailable");
    snprintf(out->sim, sizeof(out->sim), "unavailable");
    snprintf(out->service, sizeof(out->service), "unavailable");
    snprintf(out->rat, sizeof(out->rat), "unavailable");
    snprintf(out->signal, sizeof(out->signal), "unavailable");
    snprintf(out->roaming, sizeof(out->roaming), "unavailable");
    snprintf(out->operator_name, sizeof(out->operator_name), "unavailable");
    snprintf(out->transport, sizeof(out->transport), "unavailable");
    snprintf(out->internet, sizeof(out->internet), "unavailable");
    snprintf(out->sim_selection, sizeof(out->sim_selection), "unavailable");
    snprintf(out->sim_slots, sizeof(out->sim_slots), "unavailable");
    snprintf(out->updated_ms, sizeof(out->updated_ms), "unavailable");
    snprintf(out->sequence, sizeof(out->sequence), "unavailable");
}

static int set_field(cellular_state_t *out, const char *key, const char *val, size_t len) {
    if (strcmp(key, "version") == 0) copy_value(out->version, sizeof(out->version), val, len);
    else if (strcmp(key, "available") == 0) copy_value(out->available, sizeof(out->available), val, len);
    else if (strcmp(key, "permission") == 0) copy_value(out->permission, sizeof(out->permission), val, len);
    else if (strcmp(key, "sim") == 0) copy_value(out->sim, sizeof(out->sim), val, len);
    else if (strcmp(key, "service") == 0) copy_value(out->service, sizeof(out->service), val, len);
    else if (strcmp(key, "rat") == 0) copy_value(out->rat, sizeof(out->rat), val, len);
    else if (strcmp(key, "signal") == 0) copy_value(out->signal, sizeof(out->signal), val, len);
    else if (strcmp(key, "roaming") == 0) copy_value(out->roaming, sizeof(out->roaming), val, len);
    else if (strcmp(key, "operator") == 0) copy_value(out->operator_name, sizeof(out->operator_name), val, len);
    else if (strcmp(key, "transport") == 0) copy_value(out->transport, sizeof(out->transport), val, len);
    else if (strcmp(key, "internet") == 0) copy_value(out->internet, sizeof(out->internet), val, len);
    else if (strcmp(key, "sim_selection") == 0) copy_value(out->sim_selection, sizeof(out->sim_selection), val, len);
    else if (strcmp(key, "sim_slots") == 0) copy_value(out->sim_slots, sizeof(out->sim_slots), val, len);
    else if (strcmp(key, "updated_ms") == 0) copy_value(out->updated_ms, sizeof(out->updated_ms), val, len);
    else if (strcmp(key, "sequence") == 0) copy_value(out->sequence, sizeof(out->sequence), val, len);
    else return 0;  // forward-compatible: unknown keys are ignored, not guessed
    return 1;
}

int cellular_state_parse(const char *text, size_t length, cellular_state_t *out) {
    if (!out) return -1;
    cellular_state_init(out);
    if (!text) return 1;
    size_t pos = 0, lines = 0;
    while (pos < length && lines < 64) {
        size_t end = pos;
        while (end < length && text[end] != '\n') end++;
        size_t line_len = end - pos;
        if (line_len > 0) {
            const char *line = text + pos;
            const char *eq = memchr(line, '=', line_len);
            if (eq) {
                size_t klen = (size_t)(eq - line);
                size_t vlen = line_len - klen - 1;
                if (klen > 0 && klen < 32 && vlen <= 255) {
                    char key[32];
                    memcpy(key, line, klen);
                    key[klen] = '\0';
                    set_field(out, key, eq + 1, vlen);
                }
            }
            lines++;
        }
        pos = end + (end < length ? 1 : 0);
    }
    return strcmp(out->version, "1") == 0 ? 0 : 1;
}

const char *cellular_state_availability(const cellular_state_t *state) {
    if (!state) return "unavailable";
    return strcmp(state->available, "true") == 0 ? "available" : "unavailable";
}