// FIX-08.23 temporary CoreBrightness server-state probe v4 (injected ONLY into backboardd).
#include <Foundation/Foundation.h>
#include <dispatch/dispatch.h>
#include <objc/runtime.h>
#include <objc/message.h>
#include <mach-o/dyld.h>
#include <mach-o/loader.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <stdint.h>
#include <stdlib.h>
#include <mach/kern_return.h>

extern void *IOHIDServiceClientCopyProperty(void *service, void *key);
extern void *IORegistryEntryCreateCFProperty(unsigned int entry, void *key, void *allocator, unsigned int options);
extern kern_return_t IOConnectCallMethod(unsigned int conn, uint32_t selector, const uint64_t *in, uint32_t inCnt,
                                         const void *inStruct, size_t inStructCnt, uint64_t *out, uint32_t *outCnt,
                                         void *outStruct, size_t *outStructCnt);
extern kern_return_t IOConnectCallScalarMethod(unsigned int conn, uint32_t selector, const uint64_t *in, uint32_t inCnt,
                                               uint64_t *out, uint32_t *outCnt);
extern kern_return_t IOConnectCallStructMethod(unsigned int conn, uint32_t selector, const void *inStruct,
                                               size_t inStructCnt, void *outStruct, size_t *outStructCnt);

static void plog(const char *fmt, ...) {
    char buf[1300];
    va_list ap; va_start(ap, fmt);
    int n = snprintf(buf, sizeof(buf), "CBPROBE ");
    n += vsnprintf(buf + n, sizeof(buf) - n - 2, fmt, ap);
    va_end(ap);
    if (n < 0) n = 0;
    if (n > (int)sizeof(buf) - 2) n = sizeof(buf) - 2;
    buf[n++] = '\n';
    ssize_t w = write(2, buf, (size_t)n); (void)w;
}
static int looks_objc_ptr(uintptr_t p) {
    return (p >= 0x100000000ULL && (p & 0x7) == 0) || ((p >> 56) >= 0x80);
}
static NSString *safe_desc(id o) {
    if (!o) return @"(nil)";
    NSString *s = nil;
    @try { s = [o description]; } @catch (...) { s = @"<desc-exc>"; }
    if (!s) return @"(null-desc)";
    if (s.length > 200) s = [s substringToIndex:200];
    return s;
}

// ---- Dedup helpers ----
static NSString *g_seen_keys[600]; static int g_seen_n = 0;
static int seen_once_key(NSString *s) {
    if (!s) return 0;
    for (int i = 0; i < g_seen_n; i++) if ([g_seen_keys[i] isEqualToString:s]) return 0;
    if (g_seen_n < 600) g_seen_keys[g_seen_n++] = s;
    return 1;
}
static uint64_t g_io_keys[600]; static int g_io_n = 0;
static int seen_once_u64(uint64_t k) {
    for (int i = 0; i < g_io_n; i++) if (g_io_keys[i] == k) return 0;
    if (g_io_n < 600) g_io_keys[g_io_n++] = k;
    return 1;
}

static void *my_hid_copy(void *c, void *k) {
    void *r = IOHIDServiceClientCopyProperty(c, k);
    NSString *ks = k ? [(NSString *)k description] : nil;
    BOOL interesting = ks && ([ks rangeOfString:@"Brightness" options:NSCaseInsensitiveSearch].location != NSNotFound ||
                              [ks rangeOfString:@"Power" options:NSCaseInsensitiveSearch].location != NSNotFound ||
                              [ks rangeOfString:@"Display" options:NSCaseInsensitiveSearch].location != NSNotFound ||
                              [ks rangeOfString:@"Capab" options:NSCaseInsensitiveSearch].location != NSNotFound);
    if (interesting || (!r && ks && seen_once_key([NSString stringWithFormat:@"HIDNIL:%@", ks]))) {
        if (interesting || seen_once_u64((uint64_t)(uintptr_t)0)) { (void)seen_once_u64; }
        static int last_nil_logged[1] = {0}; (void)last_nil_logged;
        // For nil: already deduped by seen_once_key above. For interesting non-nil: dedupe by (svc, key, valdesc).
        if (!interesting || seen_once_key([NSString stringWithFormat:@"HIDV:%p:%@:%@", c, ks, safe_desc((id)r)]))
            plog("IOHIDProp svc=%p key=%s -> %s %s", c, ks.UTF8String, r ? object_getClassName(r) : "nil",
                 r ? safe_desc((id)r).UTF8String : "");
    }
    return r;
}
static void *my_ioreg_create(unsigned int e, void *k, void *al, unsigned int opt) {
    void *r = IORegistryEntryCreateCFProperty(e, k, al, opt);
    NSString *ks = k ? [(NSString *)k description] : nil;
    BOOL reg_int = ks && ([ks rangeOfString:@"Brightness" options:NSCaseInsensitiveSearch].location != NSNotFound ||
                          [ks rangeOfString:@"Power" options:NSCaseInsensitiveSearch].location != NSNotFound ||
                          [ks rangeOfString:@"Display" options:NSCaseInsensitiveSearch].location != NSNotFound ||
                          [ks rangeOfString:@"Capab" options:NSCaseInsensitiveSearch].location != NSNotFound ||
                          [ks rangeOfString:@"Backlight" options:NSCaseInsensitiveSearch].location != NSNotFound);
    if ((r && reg_int) || (r && seen_once_key([NSString stringWithFormat:@"REGV:%u:%@", e, ks])) ||
        (!r && ks && seen_once_key([NSString stringWithFormat:@"REG:%u:%@", e, ks]))) {
        if (r && !reg_int && !seen_once_key([NSString stringWithFormat:@"REGDONE:%u:%@", e, ks])) return r;
        // Log all non-nil properties on request and all nil keys once per (entry,key)
        plog("IORegProp entry=%u key=%s -> %s %s", e, ks.UTF8String, r ? object_getClassName(r) : "nil",
             r ? safe_desc((id)r).UTF8String : "");
    }
    return r;
}
static kern_return_t my_io_conn_method(unsigned int conn, uint32_t sel, const uint64_t *in, uint32_t inCnt,
                                        const void *inS, size_t inSCnt, uint64_t *out, uint32_t *outCnt,
                                        void *outS, size_t *outSCnt) {
    uint32_t oc = outCnt ? *outCnt : 0;
    size_t osc = outSCnt ? *outSCnt : 0;
    kern_return_t kr = IOConnectCallMethod(conn, sel, in, inCnt, inS, inSCnt, out, outCnt, outS, outSCnt);
    if (kr != 0) {
        uint64_t k = ((uint64_t)conn << 32) ^ ((uint64_t)sel << 8) ^ (uint64_t)(uint32_t)kr;
        if (seen_once_u64(k ^ 0xA000000000000000ULL))
            plog("IOConnMethod conn=0x%x sel=%u inCnt=%u kr=0x%x", conn, sel, inCnt, (unsigned)kr);
    } else if (out && oc >= 1 && out[0] != 0) {
        uint64_t k = ((uint64_t)conn << 32) ^ ((uint64_t)sel << 8) ^ (out[0] & 0xffffULL);
        if (seen_once_u64(k ^ 0xB000000000000000ULL))
            plog("IOConnMethodNZ conn=0x%x sel=%u in0=%llu out0=%llu", conn, sel,
                 (unsigned long long)(inCnt ? in[0] : 0), (unsigned long long)out[0]);
    }
    (void)osc;
    return kr;
}
static kern_return_t my_io_conn_scalar(unsigned int conn, uint32_t sel, const uint64_t *in, uint32_t inCnt,
                                       uint64_t *out, uint32_t *outCnt) {
    kern_return_t kr = IOConnectCallScalarMethod(conn, sel, in, inCnt, out, outCnt);
    uint64_t v = (out && outCnt && *outCnt) ? out[0] : 0;
    if (kr != 0 || v != 0) {
        uint64_t k = ((uint64_t)conn << 32) ^ ((uint64_t)sel << 8) ^ (v & 0xffffULL) ^ (uint32_t)kr;
        if (seen_once_u64(k ^ 0xC000000000000000ULL))
            plog("IOConnScalar conn=0x%x sel=%u in0=%llu kr=0x%x out0=%llu", conn, sel,
                 (unsigned long long)(inCnt ? in[0] : 0), (unsigned)kr, (unsigned long long)v);
    }
    return kr;
}
static kern_return_t my_io_conn_struct(unsigned int conn, uint32_t sel, const void *inS, size_t inSCnt,
                                      void *outS, size_t *outSCnt) {
    size_t osc = outSCnt ? *outSCnt : 0;
    kern_return_t kr = IOConnectCallStructMethod(conn, sel, inS, inSCnt, outS, outSCnt);
    if (kr != 0) {
        uint64_t k = ((uint64_t)conn << 32) ^ ((uint64_t)sel << 8) ^ (uint64_t)(uint32_t)kr;
        if (seen_once_u64(k ^ 0xD000000000000000ULL))
            plog("IOConnStruct conn=0x%x sel=%u kr=0x%x inSC=%zu", conn, sel, (unsigned)kr, inSCnt);
    }
    (void)osc;
    return kr;
}
struct cb_ip_s { const void *repl; const void *orig; };
__attribute__((used)) static const struct cb_ip_s cb_ip_list[] __attribute__((section("__DATA,__interpose"))) = {
    {(const void *)my_hid_copy, (const void *)&IOHIDServiceClientCopyProperty},
    {(const void *)my_ioreg_create, (const void *)&IORegistryEntryCreateCFProperty},
    {(const void *)my_io_conn_method, (const void *)&IOConnectCallMethod},
    {(const void *)my_io_conn_scalar, (const void *)&IOConnectCallScalarMethod},
    {(const void *)my_io_conn_struct, (const void *)&IOConnectCallStructMethod},
};

static id call_noarg_safe(id target, const char *selname) {
    if (!target) return nil;
    SEL s = sel_registerName(selname);
    if (![target respondsToSelector:s]) return nil;
    @try { return ((id (*)(id, SEL))objc_msgSend)(target, s); }
    @catch (...) { return nil; }
}
static id raw_obj_ivar(id self, const char *nm) {
    if (!self) return nil;
    Ivar iv = class_getInstanceVariable(object_getClass(self), nm);
    if (!iv) return nil;
    const char *te = ivar_getTypeEncoding(iv);
    if (!te || te[0] != '@') return nil;
    id v = *(id *)((char *)(void *)self + ivar_getOffset(iv));
    return looks_objc_ptr((uintptr_t)v) ? v : nil;
}
static void inspect_brt(id bt, id cont) {
    static int done = 0;
    if (done || !bt) return;
    done = 1;
    plog("BRTCTL inspect bt=%p cls=%s", bt, object_getClassName(bt));
    // Print exact IMP & owner class of getBrightnessCapabilities
    SEL gs = sel_registerName("getBrightnessCapabilities");
    Class bc = object_getClass(bt);
    for (int depth = 0; bc && depth < 6; depth++) {
        unsigned int n = 0; Method *ml = class_copyMethodList(bc, &n);
        for (unsigned int i = 0; i < n; i++) {
            const char *sn = sel_getName(method_getName(ml[i]));
            if (strstr(sn, "Capabilities") || strstr(sn, "capabilit") || strstr(sn, "forwarding") || strstr(sn, "Property")) {
                plog("BRT_METHOD cls=%s sel=%s imp=%p enc=%s", class_getName(bc), sn, (void *)method_getImplementation(ml[i]), method_getTypeEncoding(ml[i]));
            }
        }
        if (ml) free(ml);
        bc = class_getSuperclass(bc);
    }
    id cap1 = call_noarg_safe(bt, "getBrightnessCapabilities");
    plog("BRTCTL getBrightnessCapabilities -> %s desc=%s", cap1 ? object_getClassName(cap1) : "nil", safe_desc(cap1).UTF8String);
    id cap2 = call_noarg_safe(bt, "brightnessCapabilities");
    plog("BRTCTL brightnessCapabilities -> %s desc=%s", cap2 ? object_getClassName(cap2) : "nil", safe_desc(cap2).UTF8String);
    // Underlying device at offset 0x10 (from init disasm [self+0x10])
    id dev = *(id *)((char *)(void *)bt + 0x10);
    plog("BRTCTL dev@0x10=%p cls=%s desc=%s", dev, dev && looks_objc_ptr((uintptr_t)dev) ? object_getClassName(dev) : "badptr", dev && looks_objc_ptr((uintptr_t)dev) ? safe_desc(dev).UTF8String : "");
    if (dev && looks_objc_ptr((uintptr_t)dev)) {
        id dcap1 = call_noarg_safe(dev, "getBrightnessCapabilities");
        plog("DEV getBrightnessCapabilities -> %s desc=%s", dcap1 ? object_getClassName(dcap1) : "nil", safe_desc(dcap1).UTF8String);
        id dcap2 = call_noarg_safe(dev, "brightnessCapabilities");
        plog("DEV brightnessCapabilities -> %s desc=%s", dcap2 ? object_getClassName(dcap2) : "nil", safe_desc(dcap2).UTF8String);
        // dump dev ivars (up to 4 superclasses)
        Class dc = object_getClass(dev);
        for (int dp2 = 0; dc && dp2 < 4; dp2++) {
            unsigned int in = 0; Ivar *il = class_copyIvarList(dc, &in);
            for (unsigned int j = 0; j < in && j < 40; j++) {
                const char *tn = ivar_getTypeEncoding(il[j]);
                ptrdiff_t off = ivar_getOffset(il[j]);
                if (off >= 8 && off < 1024) {
                    if (tn && tn[0] == '@') {
                        id v = *(id *)((char *)(void *)dev + off);
                        if (v && looks_objc_ptr((uintptr_t)v))
                            plog("DEV_IV %s obj=%p cls=%s desc=%s", ivar_getName(il[j]), v, object_getClassName(v), safe_desc(v).UTF8String);
                        else
                            plog("DEV_IV %s rawobj=0x%lx", ivar_getName(il[j]), (unsigned long)(uintptr_t)v);
                    } else {
                        uint64_t u = *(uint64_t *)((char *)(void *)dev + (off & ~7UL));
                        plog("DEV_IV %s (%s) raw=%llx", ivar_getName(il[j]), tn, (unsigned long long)u);
                    }
                }
            }
            if (il) free(il);
            dc = class_getSuperclass(dc);
        }
        // v5: never use KVC valueForKey:@"DisplayOn" on CAWindowServerDisplay (throws
        // NSUnknownKeyException in backboardd and killed the v4 probe).
    }
    (void)cont;
}

static int raw_i64_ivar_sample(id self, const char *nm);
static id g_cont_ref = nil;
static id g_blcontrol_ref = nil;
static NSString *full_desc(id o) {
    if (!o) return @"(nil)";
    NSString *s = nil;
    @try { s = [o description]; } @catch (...) { s = @"<desc-exc>"; }
    if (!s) return @"(null-desc)";
    if (s.length > 700) s = [s substringToIndex:700];
    return s;
}
static id safe_bl_prop(id bl, NSString *key) {
    if (!bl) return nil;
    @try {
        SEL s = sel_registerName("copyBLControlPropertyWithkey:");
        if (![bl respondsToSelector:s]) return nil;
        return ((id (*)(id, SEL, id))objc_msgSend)(bl, s, key);
    } @catch (...) { return nil; }
}
static void sample_state(int tsec) {
    @try {
        id cont = g_cont_ref;
        id bt = cont ? raw_obj_ivar(cont, "_brtCtl") : nil;
        id cap = call_noarg_safe(bt, "brightnessCapabilities");
        id dev = (bt && looks_objc_ptr((uintptr_t)bt)) ? *(id *)((char *)(void *)bt + 0x10) : nil;
        id dcap = (dev && looks_objc_ptr((uintptr_t)dev)) ? call_noarg_safe(dev, "brightnessCapabilities") : nil;
        id bl = g_blcontrol_ref;
        id dm = safe_bl_prop(bl, @"DisplayMode");
        id fac = safe_bl_prop(bl, @"DisplayBrightnessFactor");
        plog("SAMPLE t=%ds bt=%p cap=%s (%s) dcap=%s dm=%s fac=%s _displayMode=%d",
             tsec, bt, cap ? object_getClassName(cap) : "nil", full_desc(cap).UTF8String,
             dcap ? object_getClassName(dcap) : "nil",
             dm ? full_desc(dm).UTF8String : "nil", fac ? full_desc(fac).UTF8String : "nil",
             bl ? raw_i64_ivar_sample(bl, "_displayMode") : -999);
    } @catch (...) {
        plog("SAMPLE t=%ds exception caught", tsec);
    }
}

typedef uintptr_t (*imp6_t)(uintptr_t, uintptr_t, uintptr_t, uintptr_t, uintptr_t, uintptr_t);
static IMP orig_start = NULL;
static IMP orig_prop = NULL;
static IMP orig_m22 = NULL;
static IMP orig_setfactor = NULL;
static int raw_i64_ivar(id self, const char *nm, int defv) {
    if (!self) return defv;
    Ivar iv = class_getInstanceVariable(object_getClass(self), nm);
    if (!iv) return defv;
    return (int)(*(long long *)((char *)(void *)self + ivar_getOffset(iv)));
}
typedef uintptr_t (*setfactor_t)(uintptr_t, uintptr_t, float, float);
static void repl_setfactor(uintptr_t self, uintptr_t cmd, float f, float l) {
    plog("BLControl setDisplayFactor:%.4f len:%.3f dm=%d", f, l, raw_i64_ivar((id)self, "_displayMode", -999));
    ((setfactor_t)orig_setfactor)(self, cmd, f, l);
}
static uintptr_t repl_m22(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    plog("BLControl m22 enter dm_before=%d a2=%s", raw_i64_ivar((id)self, "_displayMode", -999), looks_objc_ptr(a2) ? safe_desc((id)a2).UTF8String : "raw");
    uintptr_t r = ((imp6_t)orig_m22)(self, cmd, a2, a3, a4, a5);
    plog("BLControl m22 exit dm_after=%d", raw_i64_ivar((id)self, "_displayMode", -999));
    return r;
}
static int raw_i64_ivar_sample(id self, const char *nm) {
    if (!self) return -999;
    Ivar iv = class_getInstanceVariable(object_getClass(self), nm);
    if (!iv) return -999;
    return (int)(*(long long *)((char *)(void *)self + ivar_getOffset(iv)));
}
static uintptr_t repl_prop(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    if (!g_blcontrol_ref) g_blcontrol_ref = (id)self;
    uintptr_t r = ((imp6_t)orig_prop)(self, cmd, a2, a3, a4, a5);
    NSString *k = looks_objc_ptr(a2) ? safe_desc((id)a2) : nil;
    if (k && ([k rangeOfString:@"Display"].location != NSNotFound || [k rangeOfString:@"Brightness"].location != NSNotFound))
        plog("BLControl prop %s -> %s %s (dm=%d)", k.UTF8String, r ? object_getClassName((id)r) : "nil",
             r && looks_objc_ptr(r) ? safe_desc((id)r).UTF8String : "", raw_i64_ivar((id)self, "_displayMode", -999));
    return r;
}
static uintptr_t repl_start(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    uintptr_t r = ((imp6_t)orig_start)(self, cmd, a2, a3, a4, a5);
    g_cont_ref = (id)self;
    id bt = raw_obj_ivar((id)self, "_brtCtl");
    plog("Container start exit self=%p ret=%p _brtCtl=%p inspect...", (void *)self, (void *)r, bt);
    @try { inspect_brt(bt, (id)self); } @catch (...) { plog("inspect_brt exception caught (non-fatal)"); }
    return r;
}

static int g_installed = 0;
static void install_hooks(void) {
    if (g_installed) return;
    Class bl = objc_lookUpClass("BLControl");
    Class cc = objc_lookUpClass("CBDisplayContaineriOS");
    if (!bl || !cc) return;
    unsigned int n = 0; Method *ml = class_copyMethodList(bl, &n);
    for (unsigned int i = 0; i < n; i++) {
        const char *sn = sel_getName(method_getName(ml[i]));
        if (strcmp(sn, "setDisplayFactor:transitionLength:") == 0) { orig_setfactor = method_getImplementation(ml[i]); method_setImplementation(ml[i], (IMP)repl_setfactor); }
        else if (strcmp(sn, "copyBLControlPropertyWithkey:") == 0) { orig_prop = method_getImplementation(ml[i]); method_setImplementation(ml[i], (IMP)repl_prop); }
        else if (strcmp(sn, "handleDisplayModeUpdatePropertyHandler:") == 0) { orig_m22 = method_getImplementation(ml[i]); method_setImplementation(ml[i], (IMP)repl_m22); }
    }
    if (ml) free(ml);
    Method ms = class_getInstanceMethod(cc, sel_registerName("start"));
    if (ms) { orig_start = method_getImplementation(ms); method_setImplementation(ms, (IMP)repl_start); }
    g_installed = 1;
    plog("probe v5 hooks installed");
}
static void on_image_added(const struct mach_header *mh, intptr_t slide) { (void)mh; (void)slide; install_hooks(); }
__attribute__((constructor))
static void cbprobe_init(void) {
    plog("dylib v5 loaded pid=%d", getpid());
    _dyld_register_func_for_add_image(on_image_added);
    install_hooks();
    dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT, 0), ^{
        for (int i = 0; i < 40 && !g_installed; i++) { usleep(500000); install_hooks(); }
        const int schedule[] = {5, 12, 22, 35, 50};
        int prev = 0;
        for (int k = 0; k < 5; k++) {
            usleep((useconds_t)(schedule[k] - prev) * 1000000u);
            prev = schedule[k];
            sample_state(schedule[k]);
        }
    });
}
