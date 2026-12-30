// SPDX-License-Identifier: GPL-3.0-or-later

#include "identity.h"

#include <fcntl.h>
#include <unistd.h>

#include <cstdio>
#include <initializer_list>
#include <cstdlib>
#include <cstring>

#include "device_profile.h"
#include "path.h"

namespace idroid::identity {
namespace {

Identity g_id;
bool g_loaded = false;
unsigned g_scale = 3;

void set(char* dst, size_t cap, const char* v) { snprintf(dst, cap, "%s", v); }

void apply(const char* k, const char* v) {
  if (!*v) return;
  if (!strcmp(k, "machine")) set(g_id.machine, sizeof g_id.machine, v);
  else if (!strcmp(k, "board")) set(g_id.board, sizeof g_id.board, v);
  else if (!strcmp(k, "target_type")) set(g_id.target_type, sizeof g_id.target_type, v);
  else if (!strcmp(k, "hostname")) set(g_id.hostname, sizeof g_id.hostname, v);
  else if (!strcmp(k, "os_build")) set(g_id.os_build, sizeof g_id.os_build, v);
  else if (!strcmp(k, "os_version")) set(g_id.os_version, sizeof g_id.os_version, v);
  else if (!strcmp(k, "os_release")) set(g_id.os_release, sizeof g_id.os_release, v);
  else if (!strcmp(k, "kern_version")) set(g_id.kern_version, sizeof g_id.kern_version, v);
  else if (!strcmp(k, "panel_width")) g_id.panel_width = static_cast<uint32_t>(atoi(v));
  else if (!strcmp(k, "panel_height")) g_id.panel_height = static_cast<uint32_t>(atoi(v));
  else if (!strcmp(k, "panel_ppi")) g_id.panel_ppi = static_cast<uint32_t>(atoi(v));
}

}  // namespace

const Identity& get() {
  if (g_loaded) return g_id;
  g_loaded = true;
  char hp[path::kMax];
  if (path::resolve("/System/Library/Caches/idroid/identity", true, hp) != 0) return g_id;
  int fd = open(hp, O_RDONLY | O_CLOEXEC);
  if (fd < 0) return g_id;
  char buf[2048];
  ssize_t n = read(fd, buf, sizeof buf - 1);
  close(fd);
  if (n <= 0) return g_id;
  buf[n] = 0;
  for (char* line = buf; line && *line;) {
    char* nl = strchr(line, '\n');
    if (nl) *nl = 0;
    if (char* eq = strchr(line, '=')) {
      *eq = 0;
      apply(line, eq + 1);
    }
    line = nl ? nl + 1 : nullptr;
  }
  if (!g_id.panel_width || !g_id.panel_height || !g_id.panel_ppi) {
    Identity phone;
    g_id.panel_width = phone.panel_width, g_id.panel_height = phone.panel_height, g_id.panel_ppi = phone.panel_ppi;
  }
  return g_id;
}

void reset_for_test() {
  g_id = Identity{};
  g_loaded = false;
  g_scale = 3;
}

unsigned display_scale() { return g_scale; }

bool configure_display(const char* spec) {
  if (!phone()) return false;
  // PhoneDisplay and ikernel take every limit from the same hardware profile: D27 keeps
  // {320,346,390,406,460,520} with the 844/390..21/9 range, D93 adds 402 pt (native
  // 1206x2622@3, PPI 460) while retaining the upstream widths as explicit choices.
  const device_profile::DisplayProfile* dp = device_profile::display_profile_for_model(get().machine);
  if (!dp || !dp->present) return false;
  unsigned w, h, scale;
  if (sscanf(spec, "%4ux%4u@%1u", &w, &h, &scale) != 3) return false;
  for (uint32_t i = 0; i < dp->allowed_count; ++i) {
    const uint32_t points = dp->allowed_points[i];
    // PhoneDisplay rounds half-height to the nearest point: the even-point height is
    // 2 * ((points * num + den) / (2 * den)) points. D27 keeps the exact upstream
    // 844/390..21/9 bounds; D93 uses 874/402..21/9.
    const uint32_t min_half = (points * dp->min_aspect_num + dp->min_aspect_den) /
                              (2 * dp->min_aspect_den);
    const uint32_t max_half = (points * dp->max_aspect_num + dp->max_aspect_den) /
                              (2 * dp->max_aspect_den);
    if ((scale == 2 || scale == 3) && w == points * scale && h % (2 * scale) == 0 &&
        h >= 2 * min_half * scale && h <= 2 * max_half * scale) {
      char mode[32];
      snprintf(mode, sizeof mode, "%ux%u@%u", w, h, scale);
      if (strcmp(spec, mode)) continue;
      g_id.panel_width = w;
      g_id.panel_height = h;
      g_id.panel_ppi = (dp->native_ppi * w + dp->native_width / 2) / dp->native_width;
      g_scale = scale;
      return true;
    }
  }
  return false;
}

bool phone() { return strncmp(get().machine, "iPhone", 6) == 0; }
bool ios() { return phone(); }

}  // namespace idroid::identity
