// FIX-08.23 temporary CoreBrightness server-state probe v3 (injected ONLY into backboardd).
// Read-only diagnostics: swizzles preserve original behavior; writes logs to stderr (ikernel.log).
#include <Foundation/Foundation.h>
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

extern void *IOHIDServiceClientCopyProperty(void *service, void *key);
extern void *IORegistryEntryCreateCFProperty(unsigned int entry, void *key, void *allocator, unsigned int options);
extern void *IORegistryEntrySearchCFProperty(unsigned int entry, const char *plane, void *key, void *allocator, unsigned int options);

static void plog(const char *fmt, ...) {
    char buf[1200];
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
    if (!p) return "nil";
    if (!looks_objc_ptr(p)) return "raw-nonptr";
    const char *n = object_getClassName((id)p);
    return n ? n : "?";
}
static NSString *safe_desc(id o) {
    if (!o) return @"(nil)";
    NSString *s = nil;
    @try { s = [o description]; } @catch (...) { s = @"<desc-exc>"; }
    if (!s) return @"(null-desc)";
    if (s.length > 140) s = [s substringToIndex:140];
    return s;
}
static uint32_t raw_u32_ivar(id self, const char *name, uint32_t defv) {
    if (!self) return defv;
    Ivar iv = class_getInstanceVariable(object_getClass(self), name);
    if (!iv) return defv;
    ptrdiff_t off = ivar_getOffset(iv);
    if (off < 8 || off > 4096) return defv;
    return *(uint32_t *)((char *)(void *)self + off);
}
static int raw_i64_ivar(id self, const char *name, int defv) {
    if (!self) return defv;
    Ivar iv = class_getInstanceVariable(object_getClass(self), name);
    if (!iv) return defv;
    ptrdiff_t off = ivar_getOffset(iv);
    if (off < 8 || off > 4096) return defv;
    return (int)(*(long long *)((char *)(void *)self + off));
}
static id get_obj_ivar(id self, const char *nm) {
    if (!self) return nil;
    Ivar iv = class_getInstanceVariable(object_getClass(self), nm);
    if (!iv) return nil;
    const char *te = ivar_getTypeEncoding(iv);
    if (!te || te[0] != '@') return nil;
    ptrdiff_t off = ivar_getOffset(iv);
    if (off < 8 || off > 4096) return nil;
    id v = *(id *)((char *)(void *)self + off);
    return looks_objc_ptr((uintptr_t)v) ? v : nil;
}

// ---- C interpose ----
static int key_interesting(NSString *ks) {
    if (!ks) return 0;
    return ([ks rangeOfString:@"Display"].location != NSNotFound || [ks rangeOfString:@"Power"].location != NSNotFound
        || [ks rangeOfString:@"Brightness"].location != NSNotFound || [ks rangeOfString:@"AOT"].location != NSNotFound
        || [ks rangeOfString:@"AOD"].location != NSNotFound || [ks rangeOfString:@"AlwaysOn"].location != NSNotFound
        || [ks rangeOfString:@"factor"].location != NSNotFound);
}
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

// ---- Generic slot wrappers for initWithBacklight* & setup* ----
#define NSLOTS 24
static IMP orig_slots[NSLOTS];
static const char *tag_slots[NSLOTS];
static int nslots = 0;

static uintptr_t slot_dispatch(int slot, uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    const char *tag = (slot < nslots) ? tag_slots[slot] : "unk";
    id obj = (id)self;
    NSString *tagNs = [NSString stringWithUTF8String:tag];
    if ([tagNs hasPrefix:@"init"]) {
        uint32_t backlight = (uint32_t)(a2 & 0xffffffffu);
        plog("MODINIT %s enter self=%p cls=%s backlightPort=0x%x(%u) a3=0x%lx(%s) a4=%p(%s) extra_ivar_ctrl=%p",
             tag, (void *)self, safe_cls(self), backlight, backlight,
             (unsigned long)a3, safe_cls(a3), (void *)a4, safe_cls(a4), NULL);
        uintptr_t r = ((imp6_t)orig_slots[slot])(self, cmd, a2, a3, a4, a5);
        plog("MODINIT %s exit ret=%p cls=%s desc=%s", tag, (void *)r, r ? safe_cls(r) : "nil",
             r ? safe_desc((id)r).UTF8String : "nil");
        return r;
    } else {
        plog("CONTSETUP %s enter self=%p _brtCtl=%s _dispSvc=0x%x _armBl=0x%x _dispCtrlMod=%s _harmony=%s _displayMode(blc unknown)",
             tag, (void *)self, safe_cls((uintptr_t)get_obj_ivar(obj, "_brtCtl")),
             raw_u32_ivar(obj, "_displayService", 0xdead), raw_u32_ivar(obj, "_armBacklightDisplayService", 0xdead),
             safe_cls((uintptr_t)get_obj_ivar(obj, "_displayControlModule")),
             safe_cls((uintptr_t)get_obj_ivar(obj, "_harmonyContainer")));
        uintptr_t r = ((imp6_t)orig_slots[slot])(self, cmd, a2, a3, a4, a5);
        plog("CONTSETUP %s exit ret=%p(%s) _dispCtrlMod=%p(%s) _harmony=%p(%s) _brtCtl=%p(%s)",
             tag, (void *)r, safe_cls(r),
             get_obj_ivar(obj, "_displayControlModule"), safe_cls((uintptr_t)get_obj_ivar(obj, "_displayControlModule")),
             get_obj_ivar(obj, "_harmonyContainer"), safe_cls((uintptr_t)get_obj_ivar(obj, "_harmonyContainer")),
             get_obj_ivar(obj, "_brtCtl"), safe_cls((uintptr_t)get_obj_ivar(obj, "_brtCtl")));
        return r;
    }
}

static uintptr_t s0(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(0,a,b,c,d,e,f);}
static uintptr_t s1(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(1,a,b,c,d,e,f);}
static uintptr_t s2(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(2,a,b,c,d,e,f);}
static uintptr_t s3(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(3,a,b,c,d,e,f);}
static uintptr_t s4(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(4,a,b,c,d,e,f);}
static uintptr_t s5(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(5,a,b,c,d,e,f);}
static uintptr_t s6(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(6,a,b,c,d,e,f);}
static uintptr_t s7(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(7,a,b,c,d,e,f);}
static uintptr_t s8(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(8,a,b,c,d,e,f);}
static uintptr_t s9(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(9,a,b,c,d,e,f);}
static uintptr_t s10(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(10,a,b,c,d,e,f);}
static uintptr_t s11(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(11,a,b,c,d,e,f);}
static uintptr_t s12(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(12,a,b,c,d,e,f);}
static uintptr_t s13(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(13,a,b,c,d,e,f);}
static uintptr_t s14(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(14,a,b,c,d,e,f);}
static uintptr_t s15(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(15,a,b,c,d,e,f);}
static uintptr_t s16(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(16,a,b,c,d,e,f);}
static uintptr_t s17(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(17,a,b,c,d,e,f);}
static uintptr_t s18(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(18,a,b,c,d,e,f);}
static uintptr_t s19(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(19,a,b,c,d,e,f);}
static uintptr_t s20(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(20,a,b,c,d,e,f);}
static uintptr_t s21(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(21,a,b,c,d,e,f);}
static uintptr_t s22(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(22,a,b,c,d,e,f);}
static uintptr_t s23(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return slot_dispatch(23,a,b,c,d,e,f);}
static IMP repl_fns[NSLOTS] = {
    (IMP)s0,(IMP)s1,(IMP)s2,(IMP)s3,(IMP)s4,(IMP)s5,(IMP)s6,(IMP)s7,
    (IMP)s8,(IMP)s9,(IMP)s10,(IMP)s11,(IMP)s12,(IMP)s13,(IMP)s14,(IMP)s15,
    (IMP)s16,(IMP)s17,(IMP)s18,(IMP)s19,(IMP)s20,(IMP)s21,(IMP)s22,(IMP)s23
};
static void hook_slot(Class cls, SEL sel, const char *tag) {
    if (!cls || nslots >= NSLOTS) return;
    // Only hook if method is directly owned by this class (avoid clobbering shared superclass method twice with different expectations)
    Method m = class_getInstanceMethod(cls, sel);
    if (!m) { plog("hook miss sel=%s on %s", sel_getName(sel), class_getName(cls)); return; }
    // Walk class's own list to check ownership
    unsigned int n = 0; Method *ml = class_copyMethodList(cls, &n);
    Method own = NULL;
    for (unsigned int i = 0; i < n; i++) if (method_getName(ml[i]) == sel) { own = ml[i]; break; }
    if (ml) free(ml);
    if (!own) { plog("hook inherited skip sel=%s cls=%s (handled by superclass)", sel_getName(sel), class_getName(cls)); return; }
    IMP cur = method_getImplementation(own);
    for (int i = 0; i < nslots; i++) if (orig_slots[i] == cur) return; // already hooked same IMP
    tag_slots[nslots] = tag;
    orig_slots[nslots] = cur;
    method_setImplementation(own, repl_fns[nslots]);
    nslots++;
}

static void list_methods_matching(Class cls, const char *tag) {
    unsigned int n = 0;
    Method *ml = class_copyMethodList(cls, &n);
    for (unsigned int i = 0; i < n; i++) {
        const char *sn = sel_getName(method_getName(ml[i]));
        if (strstr(sn, "init") || strstr(sn, "Property") || strstr(sn, "Power") || strstr(sn, "setup") ||
            strstr(sn, "Display") || strstr(sn, "AOD") || strstr(sn, "start") || strstr(sn, "Brightness")) {
            plog("METHOD %s sel=%s enc=%s imp=%p", tag, sn, method_getTypeEncoding(ml[i]), (void *)method_getImplementation(ml[i]));
        }
    }
    if (ml) free(ml);
}

static id msg_copyProp(id target, NSString *key) {
    if (!target) return nil;
    SEL sel = sel_registerName("copyPropertyForKey:");
    if (![target respondsToSelector:sel]) return nil;
    @try {
        return ((id (*)(id, SEL, id))objc_msgSend)(target, sel, key);
    } @catch (...) { return nil; }
}

static void dump_container_full(id cont) {
    plog("DUMP container self=%p cls=%s", cont, safe_cls((uintptr_t)cont));
    unsigned int n = 0;
    Ivar *il = class_copyIvarList(object_getClass(cont), &n);
    for (unsigned int i = 0; i < n && i < 80; i++) {
        const char *nm = ivar_getName(il[i]);
        const char *te = ivar_getTypeEncoding(il[i]);
        ptrdiff_t off = ivar_getOffset(il[i]);
        if (te && te[0] == '@') {
            id v = get_obj_ivar(cont, nm);
            plog("C-IVAR %s (%s off=%td) obj=%p cls=%s desc=%s", nm, te, off, v, v ? object_getClassName(v) : "nil", v ? safe_desc(v).UTF8String : "nil");
        } else {
            uint32_t u = *(uint32_t *)((char *)(void *)cont + off);
            plog("C-IVAR %s (%s off=%td) raw32=0x%x (%u) byte0=%u", nm, te, off, u, u, u & 0xff);
        }
    }
    if (il) free(il);
    id mods = get_obj_ivar(cont, "_modules");
    if (mods) {
        NSUInteger cnt = [mods count];
        plog("MODS count=%lu", (unsigned long)cnt);
        for (NSUInteger i = 0; i < cnt && i < 32; i++) {
            id m = [mods objectAtIndex:i];
            id vOn = msg_copyProp(m, @"DisplayOn");
            id vMode = msg_copyProp(m, @"DisplayMode");
            id vBrt = msg_copyProp(m, @"DisplayBrightness");
            plog("MOD[%lu] cls=%s DisplayOn=%s(%s) DisplayMode=%s(%s) DisplayBrightness=%s(%s)",
                 (unsigned long)i, safe_cls((uintptr_t)m),
                 vOn ? safe_cls((uintptr_t)vOn) : "nil", vOn ? safe_desc(vOn).UTF8String : "nil",
                 vMode ? safe_cls((uintptr_t)vMode) : "nil", vMode ? safe_desc(vMode).UTF8String : "nil",
                 vBrt ? safe_cls((uintptr_t)vBrt) : "nil", vBrt ? safe_desc(vBrt).UTF8String : "nil");
        }
    }
    id dm = get_obj_ivar(cont, "_displayControlModule");
    if (dm) {
        id vOn = msg_copyProp(dm, @"DisplayOn");
        plog("DISPCTRLMOD direct cls=%s DisplayOn=%s(%s)", safe_cls((uintptr_t)dm), vOn ? safe_cls((uintptr_t)vOn) : "nil", vOn ? safe_desc(vOn).UTF8String : "nil");
    }
    id bt = get_obj_ivar(cont, "_brtCtl");
    if (bt) {
        list_methods_matching(object_getClass(bt), "BRTCTL_CLASS_METHODS"); // instance methods
    }
}

typedef uintptr_t (*setfactor_t)(uintptr_t, uintptr_t, float, float);
static IMP orig_setfactor = NULL;
static void repl_setfactor(uintptr_t self, uintptr_t cmd, float factor, float len) {
    plog("BLControl setDisplayFactor:%.4f transitionLength:%.3f dm=%d", factor, len, raw_i64_ivar((id)self, "_displayMode", -999));
    ((setfactor_t)orig_setfactor)(self, cmd, factor, len);
}
static IMP orig_copyprop = NULL;
static uintptr_t repl_copyprop(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    NSString *k = looks_objc_ptr(a2) ? safe_desc((id)a2) : nil;
    uintptr_t r = ((imp6_t)orig_copyprop)(self, cmd, a2, a3, a4, a5);
    if (key_interesting(k))
        plog("CONT copyPropertyForKey key=%s -> cls=%s val=%s", k.UTF8String, safe_cls(r),
             (r && looks_objc_ptr(r)) ? safe_desc((id)r).UTF8String : "raw");
    return r;
}
static IMP orig_start = NULL;
static int g_dump_count = 0;
static uintptr_t repl_start(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    plog("Container start cls=%s self=%p enter", object_getClassName((id)self), (void *)self);
    uintptr_t r = ((imp6_t)orig_start)(self, cmd, a2, a3, a4, a5);
    plog("Container start cls=%s exit ret=%p", object_getClassName((id)self), (void *)r);
    if (g_dump_count < 6) { g_dump_count++; dump_container_full((id)self); }
    return r;
}
static IMP orig_m22 = NULL;
static uintptr_t repl_m22(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    int b = raw_i64_ivar((id)self, "_displayMode", -999);
    plog("BLControl m22 enter a2=%s dm_before=%d", looks_objc_ptr(a2) ? safe_desc((id)a2).UTF8String : "raw", b);
    uintptr_t r = ((imp6_t)orig_m22)(self, cmd, a2, a3, a4, a5);
    plog("BLControl m22 exit dm_after=%d", raw_i64_ivar((id)self, "_displayMode", -999));
    return r;
}
static IMP orig_prop = NULL;
static uintptr_t repl_prop(uintptr_t self, uintptr_t cmd, uintptr_t a2, uintptr_t a3, uintptr_t a4, uintptr_t a5) {
    uintptr_t r = ((imp6_t)orig_prop)(self, cmd, a2, a3, a4, a5);
    NSString *k = looks_objc_ptr(a2) ? safe_desc((id)a2) : nil;
    if (key_interesting(k))
        plog("BLControl prop key=%s -> cls=%s val=%s (dm=%d)", k.UTF8String, safe_cls(r),
             (r && looks_objc_ptr(r)) ? safe_desc((id)r).UTF8String : "raw", raw_i64_ivar((id)self, "_displayMode", -999));
    return r;
}

static int g_installed = 0;
static void install_on_image(void) {
    if (g_installed) return;
    Class bl = objc_lookUpClass("BLControl");
    Class cc = objc_lookUpClass("CBDisplayContaineriOS");
    Class dm = objc_lookUpClass("CBDisplayModuleiOS");
    Class cm = objc_lookUpClass("CBColorModuleiOS");
    if (!bl || !cc) return;

    if (bl) {
        unsigned int n = 0; Method *ml = class_copyMethodList(bl, &n);
        for (unsigned int i = 0; i < n; i++) {
            const char *sn = sel_getName(method_getName(ml[i]));
            if (strcmp(sn, "setDisplayFactor:transitionLength:") == 0) {
                orig_setfactor = method_getImplementation(ml[i]); method_setImplementation(ml[i], (IMP)repl_setfactor);
            } else if (strcmp(sn, "copyBLControlPropertyWithkey:") == 0) {
                orig_prop = method_getImplementation(ml[i]); method_setImplementation(ml[i], (IMP)repl_prop);
            } else if (strcmp(sn, "handleDisplayModeUpdatePropertyHandler:") == 0) {
                orig_m22 = method_getImplementation(ml[i]); method_setImplementation(ml[i], (IMP)repl_m22);
            }
        }
        if (ml) free(ml);
    }
    if (cc) {
        list_methods_matching(cc, "CONTAINER");
        hook_slot(cc, sel_registerName("setupInternalBrtCtlModules"), "cont-setupInternalBrtCtlModules");
        hook_slot(cc, sel_registerName("setupInternalModules"), "cont-setupInternalModules");
        hook_slot(cc, sel_registerName("handleCBBrtCtlDisplayContainerStart"), "cont-handleCBBrtCtlDisplayContainerStart");
        hook_slot(cc, sel_registerName("handleCBDisplayContainerStart"), "cont-handleCBDisplayContainerStart");
        hook_slot(cc, sel_registerName("findBacklight"), "cont-findBacklight");
        unsigned int n = 0; Method *ml = class_copyMethodList(cc, &n);
        for (unsigned int i = 0; i < n; i++) {
            const char *sn = sel_getName(method_getName(ml[i]));
            if (strcmp(sn, "copyPropertyForKey:") == 0) {
                orig_copyprop = method_getImplementation(ml[i]); method_setImplementation(ml[i], (IMP)repl_copyprop);
            } else if (strcmp(sn, "start") == 0) {
                orig_start = method_getImplementation(ml[i]); method_setImplementation(ml[i], (IMP)repl_start);
            }
        }
        if (ml) free(ml);
    }
    if (dm) {
        list_methods_matching(dm, "DISPMOD");
        // Hook all instance methods whose selector begins with initWithBacklight
        unsigned int n = 0; Method *ml = class_copyMethodList(dm, &n);
        for (unsigned int i = 0; i < n; i++) {
            SEL s = method_getName(ml[i]); const char *sn = sel_getName(s);
            if (strncmp(sn, "initWithBacklight", 17) == 0) {
                char tag[120]; snprintf(tag, sizeof(tag), "DISPMOD.%s", sn);
                hook_slot(dm, s, tag);
            }
        }
        if (ml) free(ml);
    }
    if (cm) {
        list_methods_matching(cm, "COLMOD");
        unsigned int n = 0; Method *ml = class_copyMethodList(cm, &n);
        for (unsigned int i = 0; i < n; i++) {
            SEL s = method_getName(ml[i]); const char *sn = sel_getName(s);
            if (strncmp(sn, "initWithBacklight", 17) == 0) {
                char tag[120]; snprintf(tag, sizeof(tag), "COLMOD.%s", sn);
                hook_slot(cm, s, tag);
            }
        }
        if (ml) free(ml);
    }
    g_installed = 1;
    plog("probe v3 installed slots=%d", nslots);
}

static void on_image_added(const struct mach_header *mh, intptr_t slide) {
    (void)mh; (void)slide;
    install_on_image();
}

__attribute__((constructor))
static void cbprobe_init(void) {
    plog("dylib v3 loaded in pid=%d", getpid());
    _dyld_register_func_for_add_image(on_image_added);
    install_on_image();
    dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT, 0), ^{
        for (int i = 0; i < 20 && !g_installed; i++) { usleep(500000); install_on_image(); }
    });
}
