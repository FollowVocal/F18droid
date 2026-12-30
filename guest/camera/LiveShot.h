// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#import <CoreMedia/CoreMedia.h>
#include <stdbool.h>
#include <string.h>

#define IDROID_LIVE_INBOX "/private/var/mobile/Media/iDroidPhotoInbox"
#define IDROID_LIVE_SHOT_DIR IDROID_LIVE_INBOX "/.shots"

static inline bool liveShotValidID(const char *id, size_t len) {
  if (!id || len < 5 || len > 96 || memcmp(id, "cap-", 4)) return false;
  for (size_t i = 4; i < len; ++i) {
    char c = id[i];
    if ((c < '0' || c > '9') && (c < 'a' || c > 'f') && c != '-') return false;
  }
  return true;
}

static inline int64_t liveShotTimestamp(CMTime time) {
  if (!CMTIME_IS_NUMERIC(time) || time.value <= 0 || time.epoch != 0) return 0;
  return CMTimeConvertScale(time, 1000000000, kCMTimeRoundingMethod_Default).value;
}
