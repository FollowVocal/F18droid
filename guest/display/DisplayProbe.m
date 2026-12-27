// FIX-08.23 temporary CoreBrightness server-state probe (injected ONLY into backboardd for diagnosis).
// Writes directly to stderr (mirrored into ikernel.log by proc.cpp stdio relay). No file/system state mutated.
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

static void plog(const char *fmt, ...) {
    char buf[1100];
    va_list ap; va_start(ap, fmt);
    int n = snprintf(buf, sizeof(buf), "CBPROBE ");
    n += vsnprintf(buf + n, sizeof(buf) - n - 2, fmt, ap);
    va_end(ap);
    if (n < 0) n = 0;
    if (n > (int)sizeof(buf) - 2) n = sizeof(buf) - 2;
    buf[n++] = '\n';
    ssize_t w = write(2, buf, (size_t)n);
    (void)w;
}

static uintptr_t g_slide = 0;
static BOOL g_installed = NO;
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
    if (off < 8 || off > 2048) return defv;
    return *(int *)((char *)(void *)self + off);
}
static int looks_objc_ptr(uintptr_t p) {
    return (p >= 0x100000000ULL && (p & 0x7) == 0) || ((p >> 56) >= 0x80);
}
static const char *safe_cls(uintptr_t p) {
    if (!looks_objc_ptr(p)) return "raw-nonptr";
    const char *n = object_getClassName((id)p);
    return n ? n : "?";
}
static void dump_ivars(Class cls) {
    unsigned int n = 0;
    Ivar *list = class_copyIvarList(cls, &n);
    for (unsigned int i = 0; i < n; i++) {
        plog("IVAR cls=%s name=%s type=%s off=%td", class_getName(cls), ivar_getName(list[i]),
             ivar_getTypeEncoding(list[i]), ivar_getOffset(list[i]));
    }
    if (list) free(list);
}

typedef uintptr_t (*imp6_t)(uintptr_t, uintptr_t, uintptr_t, uintptr_t, uintptr_t, uintptr_t);

static IMP orig_init = NULL, orig_prop = NULL, orig_m22 = NULL, orig_m33 = NULL, orig_m41 = NULL, orig_m46 = NULL;
static IMP orig_start = NULL, orig_copyprop = NULL, orig_setfactor = NULL;

static uintptr_t repl_init(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    plog("BLControl init enter self=%p", (void *)self);
    uintptr_t r = ((imp6_t)orig_init)(self, cmd, a2, a3, a4, a5);
    int m = ivar_int((id)self, "_displayMode", -999);
    plog("BLControl init exit ret=%p _displayMode=%d", (void *)r, m);
    return r;
}
static uintptr_t repl_prop(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    uintptr_t r = ((imp6_t)orig_prop)(self, cmd, a2, a3, a4, a5);
    NSString *k = safe_desc((id)a2);
    if ([k isEqualToString:@"DisplayMode"] || [k rangeOfString:@"Backlight" options:NSCaseInsensitiveSearch].location != NSNotFound
        || [k rangeOfString:@"Brightness" options:NSCaseInsensitiveSearch].location != NSNotFound
        || [k rangeOfString:@"Factor" options:NSCaseInsensitiveSearch].location != NSNotFound
        || [k rangeOfString:@"Power" options:NSCaseInsensitiveSearch].location != NSNotFound) {
        plog("BLControl prop key=%s -> cls=%s val=%s (dm=%d) callerSel=%s", k.UTF8String,
             r ? safe_cls(r) : "nil", looks_objc_ptr(r) ? safe_desc((id)r).UTF8String : "raw",
             ivar_int((id)self, "_displayMode", -999), sel_getName((SEL)cmd));
    }
    return r;
}
static void log_args(const char *tag, uintptr_t self, SEL sel, uintptr_t a2, uintptr_t a3, int before, int after, const char *phase) {
    plog("BLControl %s %s self=%p sel=%s a2=%p(%s) a3=%p dm %d->%d", tag, phase, (void *)self, sel_getName(sel),
         (void *)a2, safe_cls(a2), (void *)a3, before, after);
}
static uintptr_t repl_m22(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    int b = ivar_int((id)self, "_displayMode", -999);
    NSString *d2 = looks_objc_ptr(a2) ? safe_desc((id)a2) : [NSString stringWithFormat:@"raw=0x%lx",(unsigned long)a2];
    plog("BLControl m22 call sel=%s a2desc=%s dm_before=%d", sel_getName((SEL)cmd), d2.UTF8String, b);
    uintptr_t r = ((imp6_t)orig_m22)(self, cmd, a2, a3, a4, a5);
    log_args("m22", self, (SEL)cmd, a2, a3, b, ivar_int((id)self, "_displayMode", -999), "exit");
    return r;
}
static uintptr_t repl_m33(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    int b = ivar_int((id)self, "_displayMode", -999);
    log_args("m33", self, (SEL)cmd, a2, a3, b, b, "enter");
    uintptr_t r = ((imp6_t)orig_m33)(self, cmd, a2, a3, a4, a5);
    log_args("m33", self, (SEL)cmd, a2, a3, b, ivar_int((id)self, "_displayMode", -999), "exit");
    return r;
}
static uintptr_t repl_m41(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    int b = ivar_int((id)self, "_displayMode", -999);
    log_args("m41", self, (SEL)cmd, a2, a3, b, b, "enter");
    uintptr_t r = ((imp6_t)orig_m41)(self, cmd, a2, a3, a4, a5);
    log_args("m41", self, (SEL)cmd, a2, a3, b, ivar_int((id)self, "_displayMode", -999), "exit");
    return r;
}
static uintptr_t repl_m46(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    int b = ivar_int((id)self, "_displayMode", -999);
    log_args("m46", self, (SEL)cmd, a2, a3, b, b, "enter");
    uintptr_t r = ((imp6_t)orig_m46)(self, cmd, a2, a3, a4, a5);
    log_args("m46", self, (SEL)cmd, a2, a3, b, ivar_int((id)self, "_displayMode", -999), "exit");
    return r;
}

typedef void (*setfactor_t)(uintptr_t, uintptr_t, float, double);
static void repl_setfactor(uintptr_t self, uintptr_t cmd, float factor, double len) {
    plog("BLControl setDisplayFactor:%.4f transitionLength:%.3f dm=%d", factor, len, ivar_int((id)self, "_displayMode", -999));
    ((setfactor_t)orig_setfactor)(self, cmd, factor, len);
}

typedef uintptr_t (*copyprop_t)(uintptr_t, uintptr_t, uintptr_t);
static uintptr_t repl_copyprop(uintptr_t self, uintptr_t cmd, uintptr_t a2) {
    uintptr_t r = ((copyprop_t)orig_copyprop)(self, cmd, a2);
    plog("Container copyPropertyForKey cls=%s key=%s -> cls=%s val=%s self=%p",
         object_getClassName((id)self), safe_desc((id)a2).UTF8String,
         r ? safe_cls(r) : "nil", looks_objc_ptr(r) ? safe_desc((id)r).UTF8String : "raw", (void *)self);
    return r;
}
static uintptr_t repl_start(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    plog("Container start cls=%s self=%p enter", object_getClassName((id)self), (void *)self);
    uintptr_t r = ((imp6_t)orig_start)(self, cmd, a2, a3, a4, a5);
    plog("Container start cls=%s exit ret=%p", object_getClassName((id)self), (void *)r);
    return r;
}

static void install_on_image(const struct mach_header_64 *mh) {
    if (g_installed) return;
    intptr_t slide = 0;
    BOOL found = NO;
    for (uint32_t i = 0; i < _dyld_image_count(); i++) {
        const struct mach_header_64 *h = (const struct mach_header_64 *)_dyld_get_image_header(i);
        const char *nm = _dyld_get_image_name(i);
        if (h == mh || (nm && strstr(nm, "CoreBrightness.framework/CoreBrightness"))) {
            slide = (intptr_t)h;
            // compute preferred vmaddr of __TEXT
            const struct load_command *lc = (const struct load_command *)((const uint8_t *)h + sizeof(struct mach_header_64));
            for (uint32_t k = 0; k < h->ncmds; k++) {
                if (lc->cmd == LC_SEGMENT_64) {
                    const struct segment_command_64 *sg = (const struct segment_command_64 *)lc;
                    if (strcmp(sg->segname, "__TEXT") == 0) { slide = (intptr_t)h - (intptr_t)sg->vmaddr; found = YES; break; }
                }
                lc = (const struct load_command *)((const uint8_t *)lc + lc->cmdsize);
            }
            if (!found) { slide = (intptr_t)h; }
            found = YES;
            break;
        }
    }
    if (!found) return;
    g_slide = (uintptr_t)slide;
    Class bl = objc_lookUpClass("BLControl");
    if (!bl) { plog("BLControl class not found yet"); return; }

    uintptr_t rt_init = g_slide + 0x1ba6a406cULL;
    plog("CoreBrightness slide=0x%lx rt_init_first4=0x%08x expected_word_at_slide_init", (unsigned long)g_slide,
         *(uint32_t *)(void *)rt_init);

    Method m_init = class_getInstanceMethod(bl, sel_registerName("init"));
    IMP real_init = m_init ? method_getImplementation(m_init) : NULL;
    plog("BLControl method_init IMP=%p expected_rt=%p match=%d", real_init, (void *)rt_init, real_init == (IMP)rt_init);
    if (real_init) { orig_init = real_init; method_setImplementation(m_init, (IMP)repl_init); }

    // Find methods by exact runtime IMP address (no selector-name decoding needed)
    unsigned int n = 0;
    Method *ml = class_copyMethodList(bl, &n);
    for (unsigned int i = 0; i < n; i++) {
        uintptr_t imp = (uintptr_t)method_getImplementation(ml[i]);
        uintptr_t off = imp - g_slide;
        SEL s = method_getName(ml[i]);
        const char *sn = sel_getName(s);
        struct { uintptr_t va; const char *tag; IMP repl; IMP *save; } targets[] = {
            {0x1ba5a6288ULL, "prop", (IMP)repl_prop, &orig_prop},
            {0x1ba6a8d7cULL, "m22", (IMP)repl_m22, &orig_m22},
            {0x1ba6a7038ULL, "m33", (IMP)repl_m33, &orig_m33},
            {0x1ba6a6328ULL, "m41", (IMP)repl_m41, &orig_m41},
            {0x1ba6a57c4ULL, "m46", (IMP)repl_m46, &orig_m46},
        };
        for (int j = 0; j < 5; j++) {
            if (imp == g_slide + targets[j].va) {
                plog("hook %s sel=%s imp_off=0x%lx", targets[j].tag, sn, (unsigned long)off);
                *targets[j].save = (IMP)method_getImplementation(ml[i]);
                method_setImplementation(ml[i], targets[j].repl);
            }
        }
        if (sn && (strstr(sn, "transitionToDisplayMode") || strstr(sn, "DisplayMode") || strstr(sn, "Factor") || strstr(sn, "Proxy")))
            plog("BLControl method sel=%s imp_off=0x%lx types=%s", sn, (unsigned long)off, method_getTypeEncoding(ml[i]));
    }
    if (ml) free(ml);
    dump_ivars(bl);

    Method mf = class_getInstanceMethod(bl, sel_registerName("setDisplayFactor:transitionLength:"));
    if (mf) { orig_setfactor = method_getImplementation(mf); method_setImplementation(mf, (IMP)repl_setfactor); plog("hooked setDisplayFactor"); }

    // Also list methods of CBBrightnessProxyCA and CBDisplayContaineriOS
    const char *clsNames[] = {"CBDisplayContaineriOS", "CBBrightnessProxyCA", "CBDisplayContainer", "CBDisplayStateClient"};
    for (int ci = 0; ci < 4; ci++) {
        Class cc = objc_lookUpClass(clsNames[ci]);
        if (!cc) { plog("class %s NOT FOUND", clsNames[ci]); continue; }
        dump_ivars(cc);
        unsigned int mn = 0;
        Method *mm = class_copyMethodList(cc, &mn);
        for (unsigned int i = 0; i < mn; i++) {
            const char *sn = sel_getName(method_getName(mm[i]));
            plog("CLS %s method %s imp_off=0x%lx", clsNames[ci], sn, (unsigned long)((uintptr_t)method_getImplementation(mm[i]) - g_slide));
            if (strcmp(sn, "copyPropertyForKey:") == 0 && ci == 0) {
                orig_copyprop = method_getImplementation(mm[i]);
                method_setImplementation(mm[i], (IMP)repl_copyprop);
            }
            if (strcmp(sn, "start") == 0 && ci == 0) {
                orig_start = method_getImplementation(mm[i]);
                method_setImplementation(mm[i], (IMP)repl_start);
            }
        }
        if (mm) free(mm);
    }
    g_installed = YES;
    plog("probe installation COMPLETE");
}

static void on_image_added(const struct mach_header *mh, intptr_t slide) {
    const char *nm = NULL;
    for (uint32_t i = 0; i < _dyld_image_count(); i++) {
        if (_dyld_get_image_header(i) == mh) { nm = _dyld_get_image_name(i); break; }
    }
    if (nm && strstr(nm, "CoreBrightness.framework/CoreBrightness")) {
        install_on_image((const struct mach_header_64 *)mh);
    }
}

__attribute__((constructor))
static void cbprobe_init(void) {
    plog("dylib loaded in pid=%d", getpid());
    _dyld_register_func_for_add_image(on_image_added);
    install_on_image(NULL);
    // Retry periodically for first 30s in case BLControl class not realized at load
    pthread_t th;
    // simple detached retry thread using C11 threads not needed; use GCD via Foundation dispatch
    dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT, 0), ^{
        for (int i = 0; i < 30 && !g_installed; i++) {
            usleep(1000000);
            install_on_image(NULL);
        }
    });
}
