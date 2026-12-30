// SPDX-License-Identifier: GPL-3.0-or-later
#include "../../guest/panel/ApertureGeometry.h"
#include <assert.h>
#include <stdio.h>

int main(void) {
  double hole[3];
  assert(apertureReadHole("18.33,28.67,28.67", hole));
  assert(apertureReadHole("32.68,24.32,24.32", hole));
  const char *invalid[] = {NULL, "", "20,20,", "nan,20,20", "20,inf,20", "20,20,20,7",
                           "20,20,20junk", "18,28.67,28.67", "28,32,38", "14,12,12", "24,-1,24"};
  for (unsigned i = 0; i < sizeof(invalid)/sizeof(*invalid); ++i) {
    assert(!apertureReadHole(invalid[i], hole));
    assert(apertureParseHoleState(invalid[i], hole) == -1);
  }
  assert(apertureParseHoleState("none", hole) == 0);
  assert(apertureParseHoleState("NONE", hole) == -1);
  assert(apertureParseHoleState("18.33,28.67,28.67", hole) == 1);
  for (int scale = 2; scale <= 3; ++scale) {
    for (int centre = 16; centre <= 36; ++centre) {
      double height = apertureHeight(47, centre, 24, scale);
      assert(height <= kHeight && centre - height / 2 >= kGap);
      assert(fmod(height * scale, 2) < 0.00001);
      if (centre == 16 || centre == 36)
        printf("aperture scale=%d centre=%d height=%.4f top=%.4f\n",
               scale, centre, height, centre - height / 2);
    }
  }
  assert(apertureContentScale(0.75, false) == 0.75);
  assert(apertureContentScale(0.75, true) == 1);
  assert(apertureContentScale(1.25, false) == 1);
  assert(apertureContentScale(NAN, false) == 1);
  puts("ApertureGeometryTest: PASS (101 assertions)");
}
