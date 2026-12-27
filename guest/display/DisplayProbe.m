// FIX-08.23 temporary CoreBrightness server-state probe v2 (injected ONLY into backboardd).
// Writes directly to stderr (mirrored into ikernel.log). Read-only wrt system/files; ObjC method swizzles restore behavior unchanged.
#include <Foundation/Foundation.h>
#include <objc/runtime.h>
#include <objc/message.h>
#include <mach-o/dyld.h>
#include <mach-o/loader.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>

extern void *IOHIDServiceClientCopyProperty(void *service, void *key);
extern void *IORegistryEntryCreateCFProperty(unsigned int entry, void *key, void *allocator, unsigned int options);
extern void *IORegistryEntrySearchCFProperty(unsigned int entry, const char *plane, void *key, void *allocator, unsigned int options);

static void plog(const char *fmt, ...) {
    char buf[1100];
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
static const char *safe_cls(uintptr_t p) {
    if (!looks_objc_ptr(p)) return "raw-nonptr";
    const char *n = object_getClassName((id)p);
    return n ? n : "?";
}
static NSString *safe_desc(id o) {
    if (!o) return @"(nil)";
    NSString *s = nil;
    @try { s = [o description]; } @catch (...) { s = @"<desc-exc>"; }
    if (!s) return @"(null-desc)";
    if (s.length > 160) s = [s substringToIndex:160];
    return s;
}
static int ivar_int(id self, const char *name, int defv) {
    if (!self) return defv;
    Ivar iv = class_getInstanceVariable(object_getClass(self), name);
    if (!iv) return defv;
    ptrdiff_t off = ivar_getOffset(iv);
    if (off < 8 || off > 4096) return defv;
    return *(int *)((char *)(void *)self + off);
}
static id get_obj_ivar(id self, const char *nm) {
    if (!self) return nil;
    Ivar iv = class_getInstanceVariable(object_getClass(self), nm);
    if (!iv) return nil;
    ptrdiff_t off = ivar_getOffset(iv);
    if (off < 8 || off > 4096) return nil;
    id v = *(id *)((char *)(void *)self + off);
    return looks_objc_ptr((uintptr_t)v) ? v : nil;
}
static void dump_ivars(Class cls) {
    unsigned int n = 0;
    Ivar *list = class_copyIvarList(cls, &n);
    for (unsigned int i = 0; i < n && i < 120; i++) {
        plog("IVAR cls=%s name=%s type=%s off=%td", class_getName(cls), ivar_getName(list[i]),
             ivar_getTypeEncoding(list[i]), ivar_getOffset(list[i]));
    }
    if (list) free(list);
}
static int key_interesting(NSString *ks) {
    if (!ks) return 0;
    return ([ks rangeOfString:@"Display"].location != NSNotFound || [ks rangeOfString:@"Power"].location != NSNotFound
        || [ks rangeOfString:@"Brightness"].location != NSNotFound || [ks rangeOfString:@"AOT"].location != NSNotFound
        || [ks rangeOfString:@"AOD"].location != NSNotFound || [ks rangeOfString:@"AlwaysOn"].location != NSNotFound
        || [ks rangeOfString:@"factor"].location != NSNotFound);
}

// ---- C interpose (standard __DATA,__interpose pairs: repl, &real_fn) ----
static void *my_hid_copy(void *c, void *k) {
    void *r = IOHIDServiceClientCopyProperty(c, k);
    NSString *ks = k ? [(NSString *)k description] : nil;
    if (key_interesting(ks))
        plog("IOHIDCopyProp key=%s -> cls=%s val=%s", ks.UTF8String, safe_cls((uintptr_t)r),
             (r && looks_objc_ptr((uintptr_t)r)) ? safe_desc((id)r).UTF8String : "raw");
    return r;
}
static void *my_ioreg_create(unsigned int e, void *k, void *al, unsigned int opt) {
    void *r = IORegistryEntryCreateCFProperty(e, k, al, opt);
    NSString *ks = k ? [(NSString *)k description] : nil;
    if (key_interesting(ks))
        plog("IORegCreateProp entry=%u key=%s -> cls=%s val=%s", e, ks.UTF8String, safe_cls((uintptr_t)r),
             (r && looks_objc_ptr((uintptr_t)r)) ? safe_desc((id)r).UTF8String : "raw");
    return r;
}
static void *my_ioreg_search(unsigned int e, const char *pl, void *k, void *al, unsigned int opt) {
    void *r = IORegistryEntrySearchCFProperty(e, pl, k, al, opt);
    NSString *ks = k ? [(NSString *)k description] : nil;
    if (key_interesting(ks))
        plog("IORegSearchProp entry=%u key=%s -> cls=%s val=%s", e, ks.UTF8String, safe_cls((uintptr_t)r),
             (r && looks_objc_ptr((uintptr_t)r)) ? safe_desc((id)r).UTF8String : "raw");
    return r;
}
struct cb_ip_s { const void *repl; const void *orig; };
__attribute__((used)) static const struct cb_ip_s cb_ip_list[] __attribute__((section("__DATA,__interpose"))) = {
    {(const void *)my_hid_copy, (const void *)&IOHIDServiceClientCopyProperty},
    {(const void *)my_ioreg_create, (const void *)&IORegistryEntryCreateCFProperty},
    {(const void *)my_ioreg_search, (const void *)&IORegistryEntrySearchCFProperty},
};

typedef uintptr_t (*imp6_t)(uintptr_t, uintptr_t, uintptr_t, uintptr_t, uintptr_t, uintptr_t);
static IMP orig_init = NULL, orig_prop = NULL, orig_m22 = NULL, orig_m33 = NULL, orig_m41 = NULL, orig_m46 = NULL;
static IMP orig_start = NULL, orig_copyprop = NULL, orig_setfactor = NULL;
static IMP g_harm_orig = NULL, g_harm2_orig = NULL;
static void inspect_harmony(id self);

static uintptr_t repl_init(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    plog("BLControl init enter self=%p", (void *)self);
    uintptr_t r = ((imp6_t)orig_init)(self, cmd, a2, a3, a4, a5);
    plog("BLControl init exit ret=%p _displayMode=%d", (void *)r, ivar_int((id)self, "_displayMode", -999));
    return r;
}
static uintptr_t repl_prop(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    uintptr_t r = ((imp6_t)orig_prop)(self, cmd, a2, a3, a4, a5);
    NSString *k = looks_objc_ptr(a2) ? safe_desc((id)a2) : nil;
    if (key_interesting(k))
        plog("BLControl prop key=%s -> cls=%s val=%s (dm=%d)", k ? k.UTF8String : "raw",
             r ? safe_cls(r) : "nil", (r && looks_objc_ptr(r)) ? safe_desc((id)r).UTF8String : "raw",
             ivar_int((id)self, "_displayMode", -999));
    return r;
}
static void log_args(const char *tag, uintptr_t self, SEL sel, uintptr_t a2, int b, const char *phase) {
    plog("BLControl %s %s sel=%s a2=%p(%s) dm=%d", tag, phase, sel_getName(sel), (void *)a2, safe_cls(a2), b);
}
static uintptr_t repl_m22(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    int b = ivar_int((id)self, "_displayMode", -999);
    NSString *d2 = looks_objc_ptr(a2) ? safe_desc((id)a2) : [NSString stringWithFormat:@"raw=0x%lx",(unsigned long)a2];
    plog("BLControl m22 (handleDisplayModeUpdatePropertyHandler) a2desc=%s dm_before=%d", d2.UTF8String, b);
    uintptr_t r = ((imp6_t)orig_m22)(self, cmd, a2, a3, a4, a5);
    plog("BLControl m22 exit dm_after=%d", ivar_int((id)self, "_displayMode", -999));
    return r;
}
static uintptr_t repl_m33(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    int b = ivar_int((id)self, "_displayMode", -999);
    log_args("m33(handleCADisplayArrival)", self, (SEL)cmd, a2, b, "enter");
    uintptr_t r = ((imp6_t)orig_m33)(self, cmd, a2, a3, a4, a5);
    log_args("m33(handleCADisplayArrival)", self, (SEL)cmd, a2, ivar_int((id)self, "_displayMode", -999), "exit");
    return r;
}
static uintptr_t repl_m41(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    int b = ivar_int((id)self, "_displayMode", -999);
    log_args("m41(handleCAWindowServerDisplay)", self, (SEL)cmd, a2, b, "enter");
    uintptr_t r = ((imp6_t)orig_m41)(self, cmd, a2, a3, a4, a5);
    log_args("m41(handleCAWindowServerDisplay)", self, (SEL)cmd, a2, ivar_int((id)self, "_displayMode", -999), "exit");
    return r;
}
static uintptr_t repl_m46(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    int b = ivar_int((id)self, "_displayMode", -999);
    log_args("m46(findDisplays)", self, (SEL)cmd, a2, b, "enter");
    uintptr_t r = ((imp6_t)orig_m46)(self, cmd, a2, a3, a4, a5);
    log_args("m46(findDisplays)", self, (SEL)cmd, a2, ivar_int((id)self, "_displayMode", -999), "exit");
    return r;
}
typedef void (*setfactor_t)(uintptr_t, uintptr_t, float, float);
static void repl_setfactor(uintptr_t self, uintptr_t cmd, float factor, float len) {
    plog("BLControl setDisplayFactor:%.4f transitionLength:%.3f dm=%d", factor, len, ivar_int((id)self, "_displayMode", -999));
    ((setfactor_t)orig_setfactor)(self, cmd, factor, len);
}

static uintptr_t repl_harm_prop(uintptr_t self, uintptr_t cmd, uintptr_t a2) {
    uintptr_t r = ((imp6_t)g_harm_orig)(self, cmd, a2, 0, 0, 0);
    NSString *k = looks_objc_ptr(a2) ? safe_desc((id)a2) : nil;
    plog("HARMONY1 prop cls=%s key=%s -> cls=%s val=%s", object_getClassName((id)self),
         k ? k.UTF8String : "raw", safe_cls(r), (r && looks_objc_ptr(r)) ? safe_desc((id)r).UTF8String : "raw");
    return r;
}
static uintptr_t repl_harm2_prop(uintptr_t self, uintptr_t cmd, uintptr_t a2) {
    uintptr_t r = ((imp6_t)g_harm2_orig)(self, cmd, a2, 0, 0, 0);
    NSString *k = looks_objc_ptr(a2) ? safe_desc((id)a2) : nil;
    plog("HARMONY2 prop cls=%s key=%s -> cls=%s val=%s", object_getClassName((id)self),
         k ? k.UTF8String : "raw", safe_cls(r), (r && looks_objc_ptr(r)) ? safe_desc((id)r).UTF8String : "raw");
    return r;
}

static void inspect_harmony(id self) {
    Ivar iv = class_getInstanceVariable(object_getClass(self), "_harmonyContainer");
    if (!iv) { plog("container has NO _harmonyContainer ivar"); return; }
    id h = get_obj_ivar(self, "_harmonyContainer");
    if (!h) { plog("container _harmonyContainer nil/invalid"); return; }
    Class hc = object_getClass(h);
    static void *seen[8]; static int nseen = 0;
    for (int i = 0; i < nseen; i++) if (seen[i] == (void *)hc) return;
    if (nseen < 8) seen[nseen++] = (void *)hc;
    plog("HARMONY object=%p cls=%s desc=%s", h, class_getName(hc), safe_desc(h).UTF8String);
    dump_ivars(hc);
    unsigned int in = 0;
    Ivar *il = class_copyIvarList(hc, &in);
    for (unsigned int i = 0; i < in && i < 100; i++) {
        const char *te = ivar_getTypeEncoding(il[i]);
        ptrdiff_t off = ivar_getOffset(il[i]);
        if (te && te[0] == '@' && off >= 8 && off < 4096) {
            id v = get_obj_ivar(h, ivar_getName(il[i]));
            plog("HARMONY obj ivar %s = cls=%s val=%s", ivar_getName(il[i]),
                 v ? object_getClassName(v) : "nil", v ? safe_desc(v).UTF8String : "nil");
        }
    }
    if (il) free(il);
    Method hm = class_getInstanceMethod(hc, sel_registerName("copyPropertyForKey:"));
    if (hm) {
        IMP imp = method_getImplementation(hm);
        if (!g_harm_orig && imp != orig_copyprop) {
            g_harm_orig = imp; method_setImplementation(hm, (IMP)repl_harm_prop);
            plog("hooked HARMONY1 copyPropertyForKey on %s imp=%p", class_getName(hc), (void *)imp);
        } else if (g_harm_orig && imp != g_harm_orig && imp != orig_copyprop && !g_harm2_orig) {
            g_harm2_orig = imp; method_setImplementation(hm, (IMP)repl_harm2_prop);
            plog("hooked HARMONY2 copyPropertyForKey on %s imp=%p", class_getName(hc), (void *)imp);
        }
    }
}

typedef uintptr_t (*copyprop_t)(uintptr_t, uintptr_t, uintptr_t);
static uintptr_t repl_copyprop(uintptr_t self, uintptr_t cmd, uintptr_t a2) {
    NSString *k = looks_objc_ptr(a2) ? safe_desc((id)a2) : nil;
    if (k && [k isEqualToString:@"DisplayOn"]) inspect_harmony((id)self);
    uintptr_t r = ((copyprop_t)orig_copyprop)(self, cmd, a2);
    if (key_interesting(k) || k.UTF8String == NULL || strcmp(k.UTF8String, "CBDisplayID") != 0) {
        if (key_interesting(k))
            plog("Container copyPropertyForKey cls=%s key=%s -> cls=%s val=%s", object_getClassName((id)self),
                 k.UTF8String, safe_cls(r), (r && looks_objc_ptr(r)) ? safe_desc((id)r).UTF8String : "raw");
    }
    return r;
}
static uintptr_t repl_start(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    plog("Container start cls=%s self=%p enter", object_getClassName((id)self), (void *)self);
    uintptr_t r = ((imp6_t)orig_start)(self, cmd, a2, a3, a4, a5);
    plog("Container start cls=%s exit ret=%p", object_getClassName((id)self), (void *)r);
    return r;
}

static uintptr_t g_slide = 0;
static BOOL g_installed = NO;
static void install_on_image(const struct mach_header_64 *mh) {
    if (g_installed) return;
    intptr_t slide = 0;
    BOOL found = NO;
    for (uint32_t i = 0; i < _dyld_image_count(); i++) {
        const struct mach_header_64 *h = (const struct mach_header_64 *)_dyld_get_image_header(i);
        const char *nm = _dyld_get_image_name(i);
        if (h == mh || (nm && strstr(nm, "CoreBrightness.framework/CoreBrightness"))) {
            const struct load_command *lc = (const struct load_command *)((const uint8_t *)h + sizeof(struct mach_header_64));
            for (uint32_t k = 0; k < h->ncmds; k++) {
                if (lc->cmd == LC_SEGMENT_64) {
                    const struct segment_command_64 *sg = (const struct segment_command_64 *)lc;
                    if (strcmp(sg->segname, "__TEXT") == 0) { slide = (intptr_t)h - (intptr_t)sg->vmaddr; found = YES; break; }
                }
                lc = (const struct load_command *)((const uint8_t *)lc + lc->cmdsize);
            }
            if (!found) { slide = (intptr_t)h; found = YES; }
            break;
        }
    }
    if (!found) return;
    g_slide = (uintptr_t)slide;
    Class bl = objc_lookUpClass("BLControl");
    if (!bl) { plog("BLControl class not found yet"); return; }

    Method m_init = class_getInstanceMethod(bl, sel_registerName("init"));
    IMP real_init = m_init ? method_getImplementation(m_init) : NULL;
    if (real_init) { orig_init = real_init; method_setImplementation(m_init, (IMP)repl_init); }

    unsigned int n = 0;
    Method *ml = class_copyMethodList(bl, &n);
    for (unsigned int i = 0; i < n; i++) {
        uintptr_t imp = (uintptr_t)method_getImplementation(ml[i]);
        struct { uintptr_t va; const char *tag; IMP repl; IMP *save; } targets[] = {
            {0x1ba5a6288ULL, "prop", (IMP)repl_prop, &orig_prop},
            {0x1ba6a8d7cULL, "m22", (IMP)repl_m22, &orig_m22},
            {0x1ba6a7038ULL, "m33", (IMP)repl_m33, &orig_m33},
            {0x1ba6a6328ULL, "m41", (IMP)repl_m41, &orig_m41},
            {0x1ba6a57c4ULL, "m46", (IMP)repl_m46, &orig_m46},
        };
        for (int j = 0; j < 5; j++) {
            if (imp == g_slide + targets[j].va) {
                plog("hook %s sel=%s", targets[j].tag, sel_getName(method_getName(ml[i])));
                *targets[j].save = (IMP)method_getImplementation(ml[i]);
                method_setImplementation(ml[i], targets[j].repl);
            }
        }
    }
    if (ml) free(ml);

    Method mf = class_getInstanceMethod(bl, sel_registerName("setDisplayFactor:transitionLength:"));
    if (mf) { orig_setfactor = method_getImplementation(mf); method_setImplementation(mf, (IMP)repl_setfactor); }

    Class cc = objc_lookUpClass("CBDisplayContaineriOS");
    if (cc) {
        unsigned int mn = 0;
        Method *mm = class_copyMethodList(cc, &mn);
        for (unsigned int i = 0; i < mn; i++) {
            const char *sn = sel_getName(method_getName(mm[i]));
            if (strcmp(sn, "copyPropertyForKey:") == 0) {
                orig_copyprop = method_getImplementation(mm[i]);
                method_setImplementation(mm[i], (IMP)repl_copyprop);
            } else if (strcmp(sn, "start") == 0) {
                orig_start = method_getImplementation(mm[i]);
                method_setImplementation(mm[i], (IMP)repl_start);
            }
        }
        if (mm) free(mm);
    }
    g_installed = (orig_copyprop != NULL && orig_m41 != NULL);
    plog("probe v2 installation complete=%d slide=0x%lx", g_installed, (unsigned long)g_slide);
}

static void on_image_added(const struct mach_header *mh, intptr_t slide) {
    for (uint32_t i = 0; i < _dyld_image_count(); i++) {
        if (_dyld_get_image_header(i) == mh) {
            const char *nm = _dyld_get_image_name(i);
            if (nm && strstr(nm, "CoreBrightness.framework/CoreBrightness"))
                install_on_image((const struct mach_header_64 *)mh);
            break;
        }
    }
}

__attribute__((constructor))
static void cbprobe_init(void) {
    plog("dylib v2 loaded in pid=%d", getpid());
    _dyld_register_func_for_add_image(on_image_added);
    install_on_image(NULL);
    dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT, 0), ^{
        for (int i = 0; i < 30 && !g_installed; i++) {
            usleep(1000000);
            install_on_image(NULL);
        }
    });
}
