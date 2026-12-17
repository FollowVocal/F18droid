// SPDX-License-Identifier: GPL-3.0-or-later
// R64 extended ordinary dyld_info / dyld image list regression under ikernel --scratch.
#include <crt_externs.h>
#include <dlfcn.h>
#include <errno.h>
#include <mach-o/dyld.h>
#include <mach-o/dyld_images.h>
#include <mach-o/loader.h>
#include <mach/mach.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

extern int __proc_info(int callnum, int pid, uint32_t flavor, uint64_t arg, void* buffer, int buffersize);

static int fails;
static void check(const char* name, int cond) {
  if (!cond) { printf("FAIL %s\n", name); ++fails; }
  else printf("ok   %s\n", name);
  fflush(stdout);
}

static kern_return_t query(task_dyld_info_data_t* out, mach_msg_type_number_t* count) {
  memset(out, 0, sizeof *out);
  *count = TASK_DYLD_INFO_COUNT;
  return task_info(mach_task_self(), TASK_DYLD_INFO, (task_info_t)out, count);
}

static int consistent(const task_dyld_info_data_t* info, uint32_t* count_out) {
  if (info->all_image_info_format != TASK_DYLD_ALL_IMAGE_INFO_64 || !info->all_image_info_addr ||
      info->all_image_info_size < sizeof(struct dyld_all_image_infos)) return 0;
  const struct dyld_all_image_infos* ai = (const struct dyld_all_image_infos*)(uintptr_t)info->all_image_info_addr;
  const uint32_t n = ai->infoArrayCount;
  *count_out = n;
  if (n < 1 || n > 4096 || n != _dyld_image_count()) return 0;
  for (uint32_t i = 0; i < n; ++i) {
    const struct mach_header* h = ai->infoArray[i].imageLoadAddress;
    if (h != _dyld_get_image_header(i) || (h && h->magic != MH_MAGIC_64)) return 0;
  }
  return 1;
}

static int child_check(void) {
  task_dyld_info_data_t info; mach_msg_type_number_t count; uint32_t n = 0;
  kern_return_t kr = query(&info, &count);
  if (kr != KERN_SUCCESS || count != TASK_DYLD_INFO_COUNT || !consistent(&info, &n)) return 1;
  printf("child dyld info OK: %u images\n", n);
  fflush(stdout);
  return 0;
}

int main(int argc, char** argv) {
  if (argc > 1 && !strcmp(argv[1], "child")) return child_check();

  task_dyld_info_data_t info; mach_msg_type_number_t count;
  kern_return_t kr = query(&info, &count);
  check("task_info TASK_DYLD_INFO success/count5", kr == KERN_SUCCESS && count == TASK_DYLD_INFO_COUNT);
  uint32_t n = 0;
  check("format 64, nonzero addr/size, image list matches _dyld", consistent(&info, &n));
  printf("     images=%u addr=%llx size=%llu\n", n,
         (unsigned long long)info.all_image_info_addr, (unsigned long long)info.all_image_info_size);

  const struct dyld_all_image_infos* ai = (const struct dyld_all_image_infos*)(uintptr_t)info.all_image_info_addr;
  const struct mach_header* exe = _dyld_get_image_header(0);
  int found = 0;
  for (uint32_t i = 0; i < n; ++i) if (ai->infoArray[i].imageLoadAddress == exe) found = 1;
  check("current executable present in dyld image list", found == 1);

  // Dynamic library load/unload and list consistency.
  uint32_t before = _dyld_image_count();
  void* h = dlopen("/usr/lib/libz.1.dylib", RTLD_NOW | RTLD_LOCAL);
  if (!h) h = dlopen("/usr/lib/libz.dylib", RTLD_NOW | RTLD_LOCAL);
  check("dlopen libz", h != NULL);
  if (h) {
    uint32_t during = _dyld_image_count();
    void* sym = dlsym(h, "zlibVersion");
    check("dlsym zlibVersion", sym != NULL && ((const char*(*)(void))sym)() != NULL);
    check("image count grows after dlopen", during > before);
    kr = query(&info, &count); uint32_t n2 = 0;
    check("image list consistent after dlopen", kr == KERN_SUCCESS && consistent(&info, &n2) && n2 == during);
    int rc = dlclose(h);
    check("dlclose succeeds", rc == 0);
    kr = query(&info, &count); uint32_t n3 = 0;
    check("image list consistent after dlclose", kr == KERN_SUCCESS && consistent(&info, &n3));
    printf("     image counts before=%u during=%u after=%u\n", before, during, n3);
  }

  // fork without exec: child sees a valid, independent process dyld list.
  pid_t p = fork();
  if (p == 0) _exit(child_check() == 0 ? 0 : 1);
  int status = 0;
  check("fork child query exits 0", p > 0 && waitpid(p, &status, 0) == p && WIFEXITED(status) && WEXITSTATUS(status) == 0);

  // fork + exec self: exec must reset/re-publish the process dyld image info.
  char path[1024]; uint32_t sz = sizeof path;
  int got = _NSGetExecutablePath(path, &sz) == 0;
  check("get executable path", got);
  if (got) {
    p = fork();
    if (p == 0) {
      char* args[] = {path, "child", NULL};
      execv(path, args);
      _exit(127);
    }
    status = 0;
    check("exec child query exits 0", p > 0 && waitpid(p, &status, 0) == p && WIFEXITED(status) && WEXITSTATUS(status) == 0);
  }

  // Error inputs / abnormal length / canary memory safety.
  uint64_t canary[16];
  for (int i = 0; i < 16; ++i) canary[i] = 0xAAAAAAAAAAAAAAAAull;
  mach_msg_type_number_t zero = 0;
  kr = task_info(mach_task_self(), TASK_DYLD_INFO, (task_info_t)canary, &zero);
  int untouched = 1;
  for (int i = 0; i < 16; ++i) if (canary[i] != 0xAAAAAAAAAAAAAAAAull) untouched = 0;
  check("zero count rejected/no write", (kr != KERN_SUCCESS || zero != TASK_DYLD_INFO_COUNT) && untouched);
  kr = task_info(mach_task_self(), 0x7fff, (task_info_t)canary, &zero);
  check("invalid task_info flavor rejected", kr != KERN_SUCCESS);
  // proc_info SET_DYLD_IMAGES malformed payloads: rejected with EINVAL, no crash.
  errno = 0; int r0 = __proc_info(0xf, getpid(), 0, 0, NULL, 0);
  check("proc_info SET_DYLD_IMAGES NULL/0 EINVAL", r0 == -1 && errno == EINVAL);
  uint32_t tiny[2] = {0, 0};
  errno = 0; int r1 = __proc_info(0xf, getpid(), 0, 0, tiny, 8);
  check("proc_info SET_DYLD_IMAGES short/8 EINVAL", r1 == -1 && errno == EINVAL);

  // Repeated query: stable list and no accumulator/counter leak (use current list size after dlopen/close).
  kr = query(&info, &count); uint32_t stable_n = 0;
  if (kr != KERN_SUCCESS || !consistent(&info, &stable_n)) stable_n = 0;
  int stable = stable_n != 0;
  for (int i = 0; i < 100; ++i) {
    kr = query(&info, &count); uint32_t nr = 0;
    if (kr != KERN_SUCCESS || count != TASK_DYLD_INFO_COUNT || !consistent(&info, &nr) || nr != stable_n) stable = 0;
  }
  check("100 repeated queries stable", stable);

  // Mach-O boundary: headers of all reported images have a valid 64-bit magic.
  int headers_ok = 1;
  for (uint32_t i = 0; i < n; ++i) {
    const struct mach_header_64* h = (const struct mach_header_64*)_dyld_get_image_header(i);
    if (!h || h->magic != MH_MAGIC_64) headers_ok = 0;
  }
  check("Mach-O header magic boundaries all images", headers_ok);

  printf(fails ? "FAILED %d\n" : "PASS\n", fails);
  return fails != 0;
}
