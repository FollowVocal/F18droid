// SPDX-License-Identifier: GPL-3.0-or-later

// Runs in the guest, with the Darwin AArch64 ABI, on iOS 27.2.1 (24B156).
// Entry points are public framework APIs resolved against that unslid shared cache.
// kernel/wallpaper_jpeg.cpp checks the cache UUID before mapping this relocatable code.
typedef unsigned long Word;
typedef unsigned int UInt;
typedef unsigned char Byte;
typedef void *Ref;
typedef int Result;

static const Word cvPixelFormat = 0x1b0f1abc0;
static const Word cvWidth = 0x1b0f2107c;
static const Word cvHeight = 0x1b0f210d4;
static const Word cvLock = 0x1b0f320e0;
static const Word cvBase = 0x1b0f32450;
static const Word cvStride = 0x1b0f35cf4;
static const Word cvPlaneCount = 0x1b0f328e0;
static const Word cvPlaneBase = 0x1b0f31e30;
static const Word cvPlaneStride = 0x1b0f3281c;
static const Word cvPlaneHeight = 0x1b0f323b8;
static const Word libcMalloc = 0x180551938;
static const Word cgDeviceRGB = 0x183b2c4f0;
static const Word cgBitmapCreate = 0x183b32160;
static const Word cgBitmapImage = 0x183b53288;
static const Word cfMutableData = 0x18067c96c;
static const Word cgDestination = 0x1878a7924;
static const Word jpegTypeIdentifier = 0x1e27dd398;
static const Word cgAddImage = 0x1878a70e8;
static const Word cgFinalize = 0x187892600;
static const Word cfDataLength = 0x180620f18;
static const Word cfDataBytes = 0x180620f70;
static const Word cfWriteURL = 0x1807740d0;
static const Word cfRelease = 0x180601c70;
static const Word libcFree = 0x180549494;
static const Word cvUnlock = 0x1b0f32164;
static const Word nv12FullRange = 0x34323066;
static const Word nv12VideoRange = 0x34323076;
static const Word packedBGRA = 0x42475241;

#define API(type, addr) ((type)(Word)(addr))
#define CALL0(ret, addr) API(ret (*)(void), addr)()
#define CALL1(ret, addr, t, a) API(ret (*)(t), addr)(a)
#define CALL2(ret, addr, t, u, a, b) API(ret (*)(t,u), addr)(a,b)

static __attribute__((always_inline)) inline Byte clip(int value) {
    return value < 0 ? 0 : value > 255 ? 255 : (Byte)value;
}

__attribute__((used, section(".text.export"))) int export_layer(Ref buffer, Ref url, int has_aux) {
    const int failure = -12782;
    if (!buffer || !url) return failure;
    UInt format = CALL1(UInt, cvPixelFormat, Ref, buffer);
    Word width = CALL1(Word, cvWidth, Ref, buffer);
    Word height = CALL1(Word, cvHeight, Ref, buffer);
    if (!width || !height || width > 8192 || height > 8192) return failure;
    // JPEG cannot represent the auxiliary layer. Fail before touching the output.
    if (has_aux || (format != nv12FullRange && format != nv12VideoRange && format != packedBGRA)) return failure;
    if (CALL2(int, cvLock, Ref, Word, buffer, 1)) return failure;

    Byte *rgb = 0;
    const Byte *pixels = 0;
    Word row = 0;
    Ref image = 0, space = 0, bitmap = 0, data = 0, dest = 0;
    Result result = failure;
    void (*release)(Ref) = API(void (*)(Ref), cfRelease);
    if (format == packedBGRA) {
        pixels = CALL1(const Byte *, cvBase, Ref, buffer);
        row = CALL1(Word, cvStride, Ref, buffer);
        if (!pixels || row < width * 4) goto done;
    } else {
        if (CALL1(Word, cvPlaneCount, Ref, buffer) != 2) goto done;
        const Byte *y0 = CALL2(const Byte *, cvPlaneBase, Ref, Word, buffer, 0);
        const Byte *uv0 = CALL2(const Byte *, cvPlaneBase, Ref, Word, buffer, 1);
        Word yrow = CALL2(Word, cvPlaneStride, Ref, Word, buffer, 0);
        Word uvrow = CALL2(Word, cvPlaneStride, Ref, Word, buffer, 1);
        Word yh = CALL2(Word, cvPlaneHeight, Ref, Word, buffer, 0);
        Word uvh = CALL2(Word, cvPlaneHeight, Ref, Word, buffer, 1);
        if (!y0 || !uv0 || yh < height || uvh < (height + 1) / 2 ||
            yrow < width || uvrow < ((width + 1) & ~1UL)) goto done;
        row = (width * 4 + 63) & ~63UL;
        rgb = CALL1(Byte *, libcMalloc, Word, row * height);
        if (!rgb) goto done;
        // Convert NV12 to packed BGRA with BT.709 coefficients. The two formats
        // carry different luma and chroma ranges even though their layouts match.
        int video = format == nv12VideoRange;
        for (Word j = 0; j < height; ++j) {
            const Byte *yy = y0 + j * yrow;
            const Byte *uv = uv0 + (j / 2) * uvrow;
            Byte *out = rgb + j * row;
            for (Word i = 0; i < width; ++i) {
                int y = yy[i];
                int u = (int)uv[i & ~1UL] - 128;
                int v = (int)uv[(i & ~1UL) + 1] - 128;
                int y256 = video ? (y - 16) * 298 : y * 256;
                out[4 * i + 0] = clip((y256 + (video ? 541 : 475)*u + 128) >> 8);
                out[4 * i + 1] = clip((y256 - (video ? 55 : 48)*u - (video ? 136 : 120)*v + 128) >> 8);
                out[4 * i + 2] = clip((y256 + (video ? 459 : 403)*v + 128) >> 8);
                out[4 * i + 3] = 255;
            }
        }
        pixels = rgb;
    }
    space = CALL0(Ref, cgDeviceRGB);
    if (!space) goto done;
    bitmap = API(Ref (*)(const Byte *,Word,Word,Word,Word,Ref,UInt),cgBitmapCreate)(pixels,width,height,8,row,space,0x2006);
    if (!bitmap) goto done;
    image = CALL1(Ref, cgBitmapImage, Ref, bitmap);
    if (!image) goto done;
    data = CALL2(Ref, cfMutableData, Ref, Word, 0, 0);
    if (!data) goto done;
    dest = API(Ref (*)(Ref,Ref,Word,Ref),cgDestination)(data,(Ref)jpegTypeIdentifier,1,0);
    if (!dest) goto done;
    API(void (*)(Ref,Ref,Ref),cgAddImage)(dest,image,0);
    if (!CALL1(unsigned char,cgFinalize,Ref,dest)) goto done;
    Word length = CALL1(Word,cfDataLength,Ref,data);
    const Byte *bytes = CALL1(const Byte *,cfDataBytes,Ref,data);
    if (length < 128 || !bytes || bytes[0] != 255 || bytes[1] != 216 ||
        bytes[length - 2] != 255 || bytes[length - 1] != 217) goto done;
    if (API(unsigned char (*)(Ref,Ref,Ref,int *),cfWriteURL)(url,data,0,0))
        result = 0;
done:
    if (dest) release(dest);
    if (data) release(data);
    if (image) release(image);
    if (bitmap) release(bitmap);
    if (space) release(space);
    if (rgb) CALL1(void,libcFree,Byte *,rgb);
    CALL2(int,cvUnlock,Ref,Word,buffer,1);
    return result;
}
