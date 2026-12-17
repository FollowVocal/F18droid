// SPDX-License-Identifier: GPL-3.0-or-later

#include <mach/mach.h>
#include <mach-o/dyld.h>
#include <mach-o/dyld_images.h>
#include <stdint.h>
#include <stdio.h>

int main(void) {
  task_dyld_info_data_t info = {};
  mach_msg_type_number_t count = TASK_DYLD_INFO_COUNT;
  kern_return_t kr = task_info(mach_task_self(), TASK_DYLD_INFO, (task_info_t)&info, &count);
  if (kr != KERN_SUCCESS || count != TASK_DYLD_INFO_COUNT ||
      info.all_image_info_format != TASK_DYLD_ALL_IMAGE_INFO_64 ||
      !info.all_image_info_addr || info.all_image_info_size < 16) {
    printf("TASK_DYLD_INFO: kr=%d count=%u address=%llx size=%llu format=%d\n",
           kr, count, info.all_image_info_addr, info.all_image_info_size, info.all_image_info_format);
    return 1;
  }
  const struct dyld_all_image_infos* images =
      (const struct dyld_all_image_infos*)(uintptr_t)info.all_image_info_addr;
  const struct mach_header* executable = _dyld_get_image_header(0);
  for (uint32_t i = 0; images->infoArray && i < images->infoArrayCount; ++i) {
    if (images->infoArray[i].imageLoadAddress == executable) {
      printf("TASK_DYLD_INFO: %u images in dyld's list\n", images->infoArrayCount);
      puts("done");
      return 0;
    }
  }
  puts("TASK_DYLD_INFO: executable missing from dyld's list");
  return 1;
}
