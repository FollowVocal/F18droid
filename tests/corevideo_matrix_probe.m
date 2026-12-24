#import <Foundation/Foundation.h>
#import <CoreVideo/CoreVideo.h>
#import <IOSurface/IOSurface.h>
int main(void) {
  @autoreleasepool {
    NSDictionary *attrs = @{(id)kCVPixelBufferWidthKey:@1920,(id)kCVPixelBufferHeightKey:@1080,
      (id)kCVPixelBufferPixelFormatTypeKey:@(0x34323076),(id)kCVPixelBufferIOSurfacePropertiesKey:@{}};
    CVPixelBufferPoolRef pool = NULL; CVPixelBufferRef pb = NULL;
    CVPixelBufferPoolCreate(kCFAllocatorDefault, NULL, (__bridge CFDictionaryRef)attrs, &pool);
    CVPixelBufferPoolCreatePixelBuffer(NULL, pool, &pb);
    IOSurfaceRef s = CVPixelBufferGetIOSurface(pb);
    CFTypeRef before = IOSurfaceCopyValue(s, CFSTR("IOSurfaceYCbCrMatrix"));
    NSLog(@"before=%@ format=%u stride0=%zu stride1=%zu h0=%zu h1=%zu", before,
      CVPixelBufferGetPixelFormatType(pb),
      CVPixelBufferGetBytesPerRowOfPlane(pb,0), CVPixelBufferGetBytesPerRowOfPlane(pb,1),
      CVPixelBufferGetHeightOfPlane(pb,0), CVPixelBufferGetHeightOfPlane(pb,1));
    // Model the fix: rewrite the CoreVideo matrix attachment on the emitted 420v buffer.
    CVBufferSetAttachment(pb, kCVImageBufferYCbCrMatrixKey, kCVImageBufferYCbCrMatrix_ITU_R_601_4, kCVAttachmentMode_ShouldPropagate);
    CFTypeRef after = IOSurfaceCopyValue(s, CFSTR("IOSurfaceYCbCrMatrix"));
    NSLog(@"after=%@", after);
    if (after && CFEqual(after, CFSTR("ITU_R_601_4"))) { NSLog(@"COREVIDEO_MATRIX_PROBE PASS"); return 0; }
    NSLog(@"COREVIDEO_MATRIX_PROBE FAIL"); return 1;
  }
}
