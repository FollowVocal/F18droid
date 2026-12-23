// SPDX-License-Identifier: GPL-3.0-or-later
#import <Foundation/Foundation.h>

@interface CAMLiquidShutterRenderer : NSObject
@property (nonatomic, readonly, strong) id archive;
- (instancetype)initWithDevice:(id)device
                  commandQueue:(id)commandQueue
                   pixelFormat:(NSUInteger)pixelFormat;
@end

FOUNDATION_EXPORT int FakeCameraUIInitializerCallCount(void);
