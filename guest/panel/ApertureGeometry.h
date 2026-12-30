// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <math.h>
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>

static const double kHeight = 36.67, kGap = 2, kContent = 28;

static inline bool apertureReadHole(const char *spec, double hole[3]) {
  if (!spec) return false;
  for (int i = 0; i < 3; ++i) {
    char *end;
    hole[i] = strtod(spec, &end);
    if (end == spec || !isfinite(hole[i]) || *end != (i < 2 ? ',' : '\0')) return false;
    if (i < 2) spec = end + 1;
  }
  double padded = fmax(kContent, hole[2] + 2 * kGap);
  // At most 0.015 pt combined error from formatting centre and height to two decimals.
  return hole[0] >= 12 && hole[0] <= 36 && hole[1] > 0 && hole[1] <= 130 &&
         hole[2] > 0 && hole[2] <= kHeight && padded <= 2 * (hole[0] - kGap) + 0.02;
}

// The file form used for live updates: -1 invalid (keep the previous geometry), 0 explicitly
// disabled ("none", stock layout), 1 a valid "centre,width,height" triple.
static inline int apertureParseHoleState(const char *text, double hole[3]) {
  if (!text) return -1;
  if (strcmp(text, "none") == 0) return 0;
  return apertureReadHole(text, hole) ? 1 : -1;
}

static inline double apertureHeight(double nominal, double centre, double holeHeight, double scale) {
  double wanted = fmax(nominal, fmax(kContent, holeHeight + 2 * kGap));
  double cap = fmin(kHeight, 2 * (centre - kGap));
  // Even backing pixels centre the island and cannot round upward past the cap.
  return fmin(round(wanted * scale / 2), floor(cap * scale / 2)) * 2 / scale;
}

static inline double apertureContentScale(double factor, bool card) {
  return card || !(factor > 0 && factor <= 1) ? 1 : factor;
}
