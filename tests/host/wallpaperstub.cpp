// SPDX-License-Identifier: GPL-3.0-or-later

// The host tests link kernel/proc.cpp, which asks the wallpaper encoder whether a guest path is
// its own (CI_LOSSY_COMPRESSED_INTERMEDIATES and so on are added for it). The encoder is a guest
// object built only for the device, so a host test gets this stub, which answers no: the tests
// exercise the guest's processes, not the encoder.
#include "../../kernel/wallpaper_jpeg.h"

namespace idroid::wallpaper_jpeg {

void load_metadata(const char*) {}
bool applies(const char*) { return false; }
void install(const char*) {}

}  // namespace idroid::wallpaper_jpeg
