// SPDX-License-Identifier: GPL-3.0-or-later

// idroid-photoimportd: imports stills encoded on the Android host (HEIC via
// c2.mtk.heif.encoder) into the guest Photos library through PHPhotoLibrary's
// public asset-creation API. The Camera app can only encode JPEG through the
// guest ImageIO/CMPhoto stack; when the user selects High Efficiency the host
// encodes the captured still to HEIC and drops it in iDroidPhotoInbox. This
// daemon impersonates the same Photos "add only" path a normal app uses.
//
// Files are taken from /private/var/mobile/Media/iDroidPhotoInbox/:
//   *.heic / *.jpg  -> PHAssetCreationRequest + PHAssetResourceTypePhoto
// Files are atomically renamed into done/ after Photos accepted them, and every
// outcome is appended to status.log so the host can verify the import.

#import <Foundation/Foundation.h>
#include <unistd.h>
#import <Photos/Photos.h>
#import <UniformTypeIdentifiers/UniformTypeIdentifiers.h>

static NSString *const kInbox = @"/private/var/mobile/Media/iDroidPhotoInbox";

static void appendStatus(NSString *line) {
  NSString *path = [kInbox stringByAppendingPathComponent:@"status.log"];
  NSFileManager *fm = [NSFileManager defaultManager];
  if (![fm fileExistsAtPath:path]) [fm createFileAtPath:path contents:nil attributes:nil];
  NSFileHandle *fh = [NSFileHandle fileHandleForWritingAtPath:path];
  if (!fh) return;
  @try {
    [fh seekToEndOfFile];
    [fh writeData:[[line stringByAppendingString:@"\n"] dataUsingEncoding:NSUTF8StringEncoding]];
  } @catch (NSException *e) {
  }
  [fh closeFile];
}

static NSString *timestamp(void) {
  NSDateFormatter *f = [NSDateFormatter new];
  f.dateFormat = @"yyyy-MM-dd HH:mm:ss.SSS";
  return [f stringFromDate:[NSDate date]];
}

static void ensureAuthorized(void (^done)(BOOL)) {
  PHAccessLevel level = PHAccessLevelAddOnly;
  PHAuthorizationStatus st = [PHPhotoLibrary authorizationStatusForAccessLevel:level];
  if (st == PHAuthorizationStatusAuthorized || st == PHAuthorizationStatusLimited) {
    appendStatus([NSString stringWithFormat:@"%@ auth status=%ld (ready)", timestamp(), (long)st]);
    done(YES);
    return;
  }
  appendStatus([NSString stringWithFormat:@"%@ auth status=%ld requesting", timestamp(), (long)st]);
  [PHPhotoLibrary requestAuthorizationForAccessLevel:level handler:^(PHAuthorizationStatus newStatus) {
    appendStatus([NSString stringWithFormat:@"%@ auth request result=%ld", timestamp(), (long)newStatus]);
    done(newStatus == PHAuthorizationStatusAuthorized || newStatus == PHAuthorizationStatusLimited);
  }];
}

static BOOL importing = NO;

static void pollInbox(void) {
  if (importing) return;
  NSFileManager *fm = [NSFileManager defaultManager];
  NSError *err = nil;
  NSArray<NSString *> *names = [fm contentsOfDirectoryAtPath:kInbox error:&err];
  if (!names) return;
  names = [names sortedArrayUsingSelector:@selector(compare:)];
  NSMutableArray<NSString *> *ready = [NSMutableArray array];
  for (NSString *name in names) {
    if ([name hasPrefix:@"."] || [name isEqualToString:@"status.log"] || [name isEqualToString:@"daemon.ready"])
      continue;
    NSString *lower = name.lowercaseString;
    if (![lower hasSuffix:@".heic"] && ![lower hasSuffix:@".jpg"] && ![lower hasSuffix:@".jpeg"]
        && ![lower hasSuffix:@".mov"])
      continue;
    NSString *path = [kInbox stringByAppendingPathComponent:name];
    NSDictionary *attrs = [fm attributesOfItemAtPath:path error:nil];
    if (!attrs || [attrs[NSFileSize] longLongValue] <= 0) continue;
    // Stable for one poll: waits out an in-progress host write.
    NSDate *mtime = attrs[NSFileModificationDate];
    if (mtime && -[mtime timeIntervalSinceNow] < 0.3) continue;
    if ([lower hasSuffix:@".mov"]) continue; // movies are finalized by the guest sink
    [ready addObject:name];
  }
  if (ready.count == 0) return;
  importing = YES;
  NSString *name = ready.firstObject;
  NSString *path = [kInbox stringByAppendingPathComponent:name];
  NSData *data = [NSData dataWithContentsOfFile:path];
  if (!data.length) {
    importing = NO;
    return;
  }
  NSString *lower = name.lowercaseString;
  NSString *uti = [lower hasSuffix:@".heic"] ? @"public.heic" : @"public.jpeg";
  ensureAuthorized(^(BOOL allowed) {
    if (!allowed) {
      appendStatus([NSString stringWithFormat:@"%@ fail file=%@ reason=not_authorized", timestamp(), name]);
      importing = NO;
      return;
    }
    [[PHPhotoLibrary sharedPhotoLibrary] performChanges:^{
      PHAssetCreationRequest *req = [PHAssetCreationRequest creationRequestForAsset];
      PHAssetResourceCreationOptions *opt = [PHAssetResourceCreationOptions new];
      opt.uniformTypeIdentifier = uti;
      opt.originalFilename = name;
      [req addResourceWithType:PHAssetResourceTypePhoto data:data options:opt];
    } completionHandler:^(BOOL success, NSError *error) {
      NSString *doneDir = [kInbox stringByAppendingPathComponent:@"done"];
      [[NSFileManager defaultManager] createDirectoryAtPath:doneDir withIntermediateDirectories:YES attributes:nil error:nil];
      if (success) {
        NSString *dst = [doneDir stringByAppendingPathComponent:name];
        [[NSFileManager defaultManager] removeItemAtPath:dst error:nil];
        [[NSFileManager defaultManager] moveItemAtPath:path toPath:dst error:nil];
        appendStatus([NSString stringWithFormat:@"%@ ok file=%@ bytes=%lu", timestamp(), name,
                      (unsigned long)data.length]);
      } else {
        appendStatus([NSString stringWithFormat:@"%@ fail file=%@ error=%@", timestamp(), name,
                      error.localizedDescription ?: @"unknown"]);
        // Move aside so a broken file does not spin the daemon.
        NSString *bad = [kInbox stringByAppendingPathComponent:[@"failed-" stringByAppendingString:name]];
        [[NSFileManager defaultManager] moveItemAtPath:path toPath:bad error:nil];
      }
      importing = NO;
    }];
  });
}

int main(int argc, char **argv) {
  @autoreleasepool {
    NSFileManager *fm = [NSFileManager defaultManager];
    [fm createDirectoryAtPath:kInbox withIntermediateDirectories:YES attributes:nil error:nil];
    if (![fm fileExistsAtPath:[kInbox stringByAppendingPathComponent:@"daemon.ready"]]) {
      [[NSString stringWithFormat:@"pid=%d %@", getpid(), timestamp()]
          writeToFile:[kInbox stringByAppendingPathComponent:@"daemon.ready"]
           atomically:YES encoding:NSUTF8StringEncoding error:nil];
    }
    appendStatus([NSString stringWithFormat:@"%@ daemon start pid=%d uid=%d", timestamp(), getpid(), getuid()]);
    ensureAuthorized(^(BOOL allowed) {
      appendStatus([NSString stringWithFormat:@"%@ daemon polling allowed=%d", timestamp(), allowed]);
    });
    dispatch_queue_t q = dispatch_queue_create("dev.idroid.photoimportd.poll", DISPATCH_QUEUE_SERIAL);
    dispatch_source_t timer = dispatch_source_create(DISPATCH_SOURCE_TYPE_TIMER, 0, 0, q);
    dispatch_source_set_timer(timer, dispatch_time(DISPATCH_TIME_NOW, 0),
                              300ull * NSEC_PER_MSEC, 100ull * NSEC_PER_MSEC);
    dispatch_source_set_event_handler(timer, ^{ pollInbox(); });
    dispatch_resume(timer);
    dispatch_main();
  }
  return 0;
}