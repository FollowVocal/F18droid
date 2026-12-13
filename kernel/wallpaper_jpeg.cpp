// SPDX-License-Identifier: GPL-3.0-or-later

#include "wallpaper_jpeg.h"

#include <cstring>
#include <sys/mman.h>

#include "loader.h"
#include "log.h"
#include "vm.h"

extern "C" const unsigned char wallpaper_jpeg_start[], wallpaper_jpeg_end[];

namespace idroid::wallpaper_jpeg {
namespace {

// The unslid PhotosFormats call sites and framework entry points are specific to
// the iPhone 14's iOS 27.2.1 (24B156) cache. Match its UUID before using them.
constexpr uint8_t kCacheUuid[] = {
    0x20, 0x31, 0xcc, 0x2c, 0xa3, 0x38, 0x37, 0x4f,
    0xac, 0x86, 0xd0, 0x4d, 0x7e, 0x4b, 0x2b, 0x5c,
};
constexpr char kProvider[] =
    "/System/Library/ExtensionKit/Extensions/PhotosPosterProvider.appex/PhotosPosterProvider";
constexpr uint64_t kProxyFormat = 0x1b41a920c;
constexpr uint64_t kLayerExporter = 0x1b41b2574;
constexpr uint64_t kJPEGType = 0x1e0bdcdb8;

constexpr uint32_t adrp(uint64_t from, uint64_t to, uint32_t reg) {
  const uint32_t delta = static_cast<uint32_t>((to >> 12) - (from >> 12)) & 0x1fffff;
  return 0x90000000 | (delta & 3) << 29 | (delta >> 2) << 5 | reg;
}

}  // namespace

bool applies(const char* path) {
  return strcmp(path, kProvider) == 0 && loader::g_cache.base == 0x180000000 &&
         memcmp(loader::g_cache.uuid, kCacheUuid, sizeof kCacheUuid) == 0;
}

void install(const char* path) {
  if (!applies(path)) return;
  const size_t size = wallpaper_jpeg_end - wallpaper_jpeg_start;
  uint64_t helper = 0;
  if (!size || vm::map_anon(&helper, size, 0, 1, PROT_READ | PROT_WRITE)) return;
  if (!vm::write_code(helper, wallpaper_jpeg_start, size)) {
    vm::deallocate(helper, size);
    return;
  }

  // These changes belong to this extension's private mappings. Other PhotosFormats
  // clients keep their firmware encoders and the same on-disk cache.
  constexpr uint32_t proxy[] = {
      adrp(kProxyFormat, kJPEGType, 8),
      0xf9400100 | static_cast<uint32_t>(((kJPEGType & 0xfff) / 8) << 10),
      0xd503201f,  // nop
  };
  const uint32_t jump[] = {
      0xd2800010 | static_cast<uint32_t>((helper & 0xffff) << 5),
      0xf2a00010 | static_cast<uint32_t>(((helper >> 16) & 0xffff) << 5),
      0xf2c00010 | static_cast<uint32_t>(((helper >> 32) & 0xffff) << 5),
      0xd61f0200,  // br x16
  };
  uint32_t original[sizeof jump / sizeof jump[0]];
  memcpy(original, reinterpret_cast<const void*>(kLayerExporter), sizeof original);
  if (!vm::write_code(kLayerExporter, jump, sizeof jump)) {
    vm::deallocate(helper, size);
    return;
  }
  if (!vm::write_code(kProxyFormat, proxy, sizeof proxy)) {
    if (vm::write_code(kLayerExporter, original, sizeof original))
      vm::deallocate(helper, size);
    return;
  }
  ILOG(kLoad, "PhotosPosterProvider: installed static JPEG wallpaper encoder");
}

}  // namespace idroid::wallpaper_jpeg
