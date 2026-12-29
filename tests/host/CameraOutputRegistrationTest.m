// SPDX-License-Identifier: GPL-3.0-or-later
// R117-CAMERA-10.9 offline provider output-registration and stream-lifecycle tests.
// This is a host mock of 22G100 CMCapture's per-output setProperty:value: traffic,
// NOT a real Guest runtime test.
#import <Foundation/Foundation.h>
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include "../../guest/camera/provider.m"

static struct StreamState state;
void *CMBaseObjectGetDerivedStorage(CFTypeRef stream) { (void)stream; return &state; }
const void *FigCaptureDeviceGetClassID(void) { abort(); }
const void *FigCaptureStreamGetClassID(void) { abort(); }
int CMDerivedObjectCreate(CFAllocatorRef a, const void *b, const void *c, CFTypeRef *d) {
  (void)a; (void)b; (void)c; (void)d; abort();
}
void registerVideoEncoder(OSType codec, NSString *identifier) { (void)codec; (void)identifier; }
bool cameraEncoderStarting(void) { return false; }

static const char *log_path = "/tmp/r117-camera-109-output-registration.log";
static NSString *const kPrimary = @"PrimaryScaler";
static NSString *const kStill = @"StillImage";
static NSString *const kMetadata = @"Metadata";
static NSString *const kRaw = @"Raw";
static CFTypeRef stream = CFSTR("registration-stream");

static void reset_state(const char *device) {
  if (state.lockInit) stream_dispose(stream);
  memset(&state, 0, sizeof(state));
  pthread_mutex_init(&state.lock, NULL);
  pthread_cond_init(&state.done, NULL);
  state.lockInit = true;
  state.device = device;
  state.width = 64;
  state.height = 48;
  state.port = CFRetain((CFStringRef)kPrimary);
  state.unique = CFRetain((CFStringRef)kPrimary);
}

static void assert_log_contains(const char *needle) {
  static char buf[262144];
  fflush(stderr);
  FILE *f = fopen(log_path, "r");
  assert(f);
  size_t n = fread(buf, 1, sizeof(buf) - 1, f);
  buf[n] = '\0';
  fclose(f);
  if (!strstr(buf, needle)) {
    fprintf(stdout, "missing log: %s\n--- log ---\n%s\n", needle, buf);
    assert(0);
  }
}

static CVPixelBufferPoolRef make_pool(void) {
  NSDictionary *attrs = @{(id)kCVPixelBufferWidthKey: @64,
                          (id)kCVPixelBufferHeightKey: @48,
                          (id)kCVPixelBufferPixelFormatTypeKey:
                              @(kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange)};
  CVPixelBufferPoolRef pool = NULL;
  assert(!CVPixelBufferPoolCreate(NULL, NULL, (CFDictionaryRef)attrs, &pool));
  return pool;
}

static void add_handler(NSString *name, id block, NSString *innerKey) {
  NSDictionary *inner = @{innerKey: [[block copy] autorelease]};
  set(stream, CFSTR("VideoOutputHandlers"), (CFTypeRef)@{name: inner});
}

static void add_config(NSString *name, CVPixelBufferPoolRef pool) {
  set(stream, CFSTR("VideoOutputConfigurations"),
      (CFTypeRef)@{name: @{@"BufferPool": (id)pool}});
}

static void output_registration_and_enabled_tests(void) {
  reset_state("/dev/null");
  __block int called = 0;
  FrameHandler pixel = ^(CVPixelBufferRef image, CMTime pts) {
    (void)image; (void)pts; called++;
  };
  id dict = ^(CFDictionaryRef d, CMTime pts) { (void)d; (void)pts; };
  // Emulate the 22G100 _registerStreamOutputHandlers sequence: one output per call.
  add_handler(kPrimary, pixel, @"PixelBufferHandler");
  add_handler(@"SecondaryScaler", pixel, @"PixelBufferHandler");
  add_handler(kStill, pixel, @"PixelBufferHandler");
  add_handler(@"StillImageQuadra", pixel, @"PixelBufferHandler");
  add_handler(@"Raw", pixel, @"PixelBufferHandler");
  add_handler(@"IntermediateTap", pixel, @"PixelBufferHandler");
  add_handler(@"PointCloud", pixel, @"PixelBufferHandler");
  add_handler(@"Depth", pixel, @"PixelBufferHandler");
  add_handler(@"StillImageIntermediateTap", pixel, @"PixelBufferHandler");
  add_handler(kMetadata, dict, @"DictionaryHandler");
  NSDictionary *handlers = state.properties[@"VideoOutputHandlers"];
  assert([handlers isKindOfClass:[NSDictionary class]]);
  assert(handlers.count == 10);
  assert(handlers[@"PrimaryScaler"][@"PixelBufferHandler"] != nil);
  assert(handlers[@"Metadata"][@"DictionaryHandler"] != nil);
  assert(handlers[@"StillImage"][@"PixelBufferHandler"] != nil);

  // Emulate _setStreamOutputsEnabled:streamingOutputs:onDemandStillOutputs: per-key writes.
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kRaw: @YES});
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kStill: @YES});
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kPrimary: @YES});
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kRaw: @NO});
  NSDictionary *enabled = state.properties[@"VideoOutputsEnabled"];
  assert(enabled.count == 3);
  assert([enabled[@"PrimaryScaler"] boolValue]);
  assert([enabled[@"StillImage"] boolValue]);
  assert(![enabled[@"Raw"] boolValue]);

  CVPixelBufferPoolRef pool = make_pool();
  add_config(kPrimary, pool);
  add_config(kStill, pool);
  add_config(kRaw, pool);
  NSDictionary *configs = state.properties[@"VideoOutputConfigurations"];
  assert(configs.count == 3);
  assert(configs[@"PrimaryScaler"][@"BufferPool"] != nil);
  assert(configs[@"StillImage"][@"BufferPool"] != nil);
  CVPixelBufferPoolRelease(pool);

  // NSNull removes only that outputID, leaving the others intact.
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kRaw: [NSNull null]});
  assert(state.properties[@"VideoOutputsEnabled"][@"PrimaryScaler"] != nil);
  assert(state.properties[@"VideoOutputsEnabled"][@"Raw"] == nil);

  CFTypeRef copied = NULL;
  assert(!stream_copy(stream, CFSTR("VideoOutputHandlers"), NULL, &copied));
  assert(((NSDictionary *)copied).count == 10);
  CFRelease(copied);
  stream_dispose(stream);
  puts("OutputRegistrationTest: PASS");
  puts("VideoOutputsEnabledTest: PASS");
}

static void pixel_handler_and_start_tests(void) {
  reset_state("/dev/null");
  __block int callbacks = 0;
  FrameHandler pixel = ^(CVPixelBufferRef image, CMTime pts) {
    (void)image; (void)pts; callbacks++;
  };
  id dict = ^(CFDictionaryRef d, CMTime pts) { (void)d; (void)pts; };
  add_handler(kPrimary, pixel, @"PixelBufferHandler");
  add_handler(kMetadata, dict, @"DictionaryHandler");
  CVPixelBufferPoolRef pool = make_pool();
  add_config(kPrimary, pool);
  add_config(kStill, pool);  // Still config exists, still handler intentionally absent.
  CVPixelBufferPoolRelease(pool);
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kStill: @YES});
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kPrimary: @YES});

  assert(start_stream(stream) == 0);
  assert_log_contains("camera-diag: start outputs=1 handlers=2 pixel_handler=yes still=no");
  assert_log_contains("camera-diag: out name=StillImage enabled=yes handler=no pool=yes role=still action=incomplete");
  assert_log_contains("camera-diag: out name=PrimaryScaler enabled=yes handler=yes pool=yes role=preview action=use");
  stream_dispose(stream);
  puts("PixelBufferHandlerTest: PASS");
  puts("StillImageHandlerTest: PASS (missing still does not block preview)");
}

static void still_handler_ready_test(void) {
  reset_state("/dev/null");
  FrameHandler pixel = ^(CVPixelBufferRef image, CMTime pts) { (void)image; (void)pts; };
  add_handler(kPrimary, pixel, @"PixelBufferHandler");
  add_handler(kStill, pixel, @"PixelBufferHandler");
  CVPixelBufferPoolRef pool = make_pool();
  add_config(kPrimary, pool);
  add_config(kStill, pool);
  CVPixelBufferPoolRelease(pool);
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kPrimary: @YES});
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kStill: @YES});
  assert(start_stream(stream) == 0);
  assert_log_contains("camera-diag: start outputs=2 handlers=2 pixel_handler=yes still=yes");
  stream_dispose(stream);
  puts("StillImageHandlerTest: PASS (independent still ready)");
}

static void lifecycle_restart_test(void) {
  reset_state("/dev/null");
  FrameHandler pixel = ^(CVPixelBufferRef image, CMTime pts) { (void)image; (void)pts; };
  add_handler(kPrimary, pixel, @"PixelBufferHandler");
  CVPixelBufferPoolRef pool = make_pool();
  add_config(kPrimary, pool);
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kPrimary: @YES});
  for (int i = 0; i < 3; ++i) {
    assert(start_stream(stream) == 0);
    // A second start while active returns already_running=0, not a second fd.
    assert(start_stream(stream) == 0);
    assert(stop_stream(stream) == 0);
  }
  CVPixelBufferPoolRelease(pool);
  stream_dispose(stream);
  puts("StreamLifecycleTest: PASS");
  puts("CameraRestartTest: PASS");

}

@interface OutputOwnerProbe : NSObject
@end
static unsigned releasedOwners;
@implementation OutputOwnerProbe
- (void)dealloc {
  assert(!pthread_mutex_trylock(&state.lock));
  pthread_mutex_unlock(&state.lock);
  ++releasedOwners;
  [super dealloc];
}
@end

static void output_release_test(void) {
  reset_state("/dev/null");
  releasedOwners = 0;
  @autoreleasepool {
    OutputOwnerProbe *probe = [OutputOwnerProbe new];
    FrameHandler block = Block_copy(^(CVPixelBufferRef image, CMTime pts) {
      (void)image; (void)pts; [probe description];
    });
    add_handler(kPrimary, block, @"PixelBufferHandler");
    Block_release(block);
    [probe release];
  }
  assert(releasedOwners == 0);
  assert(stop_stream(stream) == 0);
  // CMCapture can restart without registering again. Unregister explicitly,
  // then require the callback's captured owner to be released.
  assert(releasedOwners == 0);
  @autoreleasepool {
    set(stream, CFSTR("VideoOutputHandlers"), (CFTypeRef)@{kPrimary: [NSNull null]});
  }
  assert(releasedOwners == 1);
  stream_dispose(stream);
  puts("OutputReleaseTest: PASS (stop retains registration; unregister releases callback)");
}

static void error_tests(void) {
  // outputs=0.
  reset_state("/dev/null");
  assert(start_stream(stream) == -12780);
  assert_log_contains("camera-diag: start outputs=0 handlers=0 pixel_handler=no still=no");
  assert_log_contains("camera-diag: start exit status=-12780 reason=no_outputs");
  stream_dispose(stream);

  // handler=NULL for requested preview -> explicit abort, never a fake output.
  reset_state("/dev/null");
  CVPixelBufferPoolRef pool = make_pool();
  add_config(kPrimary, pool);
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kPrimary: @YES});
  assert(start_stream(stream) == -12780);
  assert_log_contains("camera-diag: start abort reason=incomplete_preview_output handler=no pool=yes");
  assert_log_contains("camera-diag: start exit status=-12780 reason=no_outputs");
  stream_dispose(stream);

  // invalid configuration: handler present, BufferPool absent.
  reset_state("/dev/null");
  FrameHandler pixel = ^(CVPixelBufferRef image, CMTime pts) { (void)image; (void)pts; };
  add_handler(kPrimary, pixel, @"PixelBufferHandler");
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kPrimary: @YES});
  assert(start_stream(stream) == -12780);
  assert_log_contains("camera-diag: start abort reason=incomplete_preview_output handler=yes pool=no");
  stream_dispose(stream);

  // PixelBuffer allocation failure: drain the single-buffer pool, pump must survive.
  reset_state("/dev/null");
  NSDictionary *attrs = @{(id)kCVPixelBufferWidthKey: @16,
                          (id)kCVPixelBufferHeightKey: @16,
                          (id)kCVPixelBufferPixelFormatTypeKey:
                              @(kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange)};
  CVPixelBufferPoolRef tiny = NULL;
  assert(!CVPixelBufferPoolCreate(NULL, NULL, (CFDictionaryRef)attrs, &tiny));
  NSMutableArray *held = [NSMutableArray array];
  // Provider passes kCVPixelBufferPoolAllocationThresholdKey=6 for preview;
  // hold six buffers so the seventh allocation is refused by CoreVideo.
  for (int i = 0; i < 6; ++i) {
    CVPixelBufferRef b = NULL;
    assert(!CVPixelBufferPoolCreatePixelBuffer(NULL, tiny, &b));
    [held addObject:(id)b];
    CVPixelBufferRelease(b);
  }
  __block int got = 0;
  FrameHandler failing = ^(CVPixelBufferRef image, CMTime pts) { (void)image; (void)pts; got++; };
  add_handler(kPrimary, failing, @"PixelBufferHandler");
  add_config(kPrimary, tiny);
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kPrimary: @YES});
  FILE *input = tmpfile();
  assert(input);
  struct FrameSize sizes[] = {{16, 16}, {16, 16}};
  assert(fwrite(sizes, sizeof sizes, 1, input) == 1);
  int64_t ts = 1;
  uint8_t tag = 0, zero[16 * 16 * 3 / 2] = {0};
  assert(fwrite(&tag, 1, 1, input) == 1 && fwrite(&ts, sizeof ts, 1, input) == 1 &&
         fwrite(zero, sizeof zero, 1, input) == 1);
  rewind(input);
  state.control = dup(fileno(input)) + 1;
  state.pumping = true;
  pump(CFRetain(stream), dup(fileno(input)), state.session, (CFStringRef)kPrimary);
  fclose(input);
  assert(got == 0);  // allocation failure is skipped, not fabricated.
  CVPixelBufferPoolRelease(tiny);
  stream_dispose(stream);

  // stream stop and repeated start/stop on a non-existent node surface open failure.
  reset_state("/dev/idroid-camera-109-missing");
  add_handler(kPrimary, pixel, @"PixelBufferHandler");
  add_config(kPrimary, make_pool());
  set(stream, CFSTR("VideoOutputsEnabled"), (CFTypeRef)@{kPrimary: @YES});
  for (int i = 0; i < 2; ++i) {
    assert(start_stream(stream) == -12780);
    assert_log_contains("camera-diag: start exit status=-12780 reason=open_failed errno=");
  }
  stream_dispose(stream);
  puts("ErrorOutputsZeroTest: PASS");
  puts("ErrorHandlerNullTest: PASS");
  puts("ErrorInvalidConfigurationTest: PASS");
  puts("ErrorPixelBufferAllocationTest: PASS");
  puts("ErrorRepeatedStartStopTest: PASS");
}

// Exercise production metering serialization on a real local stream socket.
static void metering_commands(void) {
  reset_state("/dev/null");
  int sockets[2];
  assert(socketpair(AF_UNIX, SOCK_STREAM, 0, sockets) == 0);
  start_controls(&state, sockets[0]);
  assert(set(stream, CFSTR("ExposureBias"), (CFTypeRef)@1024) == 0);
  unsigned char bytes[5];
  assert(recv(sockets[1], bytes, 1, MSG_DONTWAIT) == 1 && bytes[0] == 108);
  NSDictionary *point = @{@"hStart": @0, @"vStart": @0, @"width": @10, @"height": @10};
  assert(set(stream, CFSTR("AFWindowParams"), (CFTypeRef)@[point]) == 0);
  assert(recv(sockets[1], bytes, sizeof(bytes), MSG_DONTWAIT) == -1 && errno == EAGAIN);
  preview_crop(&state, 1920, 1080);
  assert(recv(sockets[1], bytes, sizeof(bytes), MSG_DONTWAIT) == sizeof(bytes));
  const unsigned char wanted[] = {128, 7, 128, 4, 56};
  assert(memcmp(bytes, wanted, sizeof(bytes)) == 0);
  assert(set(stream, CFSTR("AFWindowParams"), NULL) == 0);
  assert(recv(sockets[1], bytes, 1, MSG_DONTWAIT) == 1 && bytes[0] == 7);
  assert(set(stream, CFSTR("ExposureBias"), NULL) == 0);
  assert(recv(sockets[1], bytes, 1, MSG_DONTWAIT) == 1 && bytes[0] == 96);
  stop_stream(stream);
  close(sockets[1]);
  puts("CameraMeteringWireTest: PASS");
}

int main(void) {
  @autoreleasepool {
    if (!freopen(log_path, "w", stderr)) { perror("freopen"); return 2; }
    output_registration_and_enabled_tests();
    pixel_handler_and_start_tests();
    still_handler_ready_test();
    lifecycle_restart_test();
    output_release_test();
    error_tests();
    metering_commands();
    puts("CameraOutputRegistrationTest: PASS");
  }
  return 0;
}
