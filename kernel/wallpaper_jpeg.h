// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once

namespace idroid::wallpaper_jpeg {

void load_metadata(const char* cache_dir);
bool applies(const char* path);
void install(const char* path);

}  // namespace idroid::wallpaper_jpeg
