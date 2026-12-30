// SPDX-License-Identifier: GPL-3.0-or-later
#import <UIKit/UIKit.h>
#import <objc/runtime.h>
#include <math.h>
#include <string.h>

static Class automaticClass;
static Class keyboardWindowClass;
static void (*originalLayout)(id, SEL);
static CGSize (*originalSizeForInputMode)(id, SEL, id, id, long);


static BOOL nearPoint(CGFloat x, CGFloat y) {
    return fabs(x - y) <= 0.5;
}

static void layoutKeyboard(UIView *view, SEL cmd) {
    originalLayout(view, cmd);

    UIWindow *window = view.window;
    if (![NSThread isMainThread] || ![window isKindOfClass:keyboardWindowClass] ||
        view.hidden || !CGAffineTransformIsIdentity(view.transform)) return;

    CGRect screen = window.screen.bounds;
    CGRect frame = [view convertRect:view.bounds toView:window];
    if (screen.size.width >= screen.size.height ||
        !nearPoint(window.bounds.size.width, screen.size.width) ||
        !nearPoint(window.bounds.size.height, screen.size.height) ||
        !nearPoint(CGRectGetMinX(frame), CGRectGetMinX(window.bounds)) ||
        !nearPoint(frame.size.width, screen.size.width)) return;

    for (UIView *keyboard in view.subviews) {
        if (![keyboard isMemberOfClass:automaticClass] || keyboard.hidden ||
            !CGAffineTransformIsIdentity(keyboard.transform)) continue;
        CGRect box = keyboard.frame;
        CGFloat margin = (view.bounds.size.width - box.size.width) / 2;
        if (!(margin > 0.5) || !nearPoint(box.origin.x - view.bounds.origin.x, margin) ||
            !nearPoint(box.size.height, view.bounds.size.height)) continue;

        // UIKit laid out the keys for the full screen inside a narrower, centered compatibility
        // box. Expand that box and keep its children and hit testing in the same coordinate space.
        BOOL autosizes = keyboard.autoresizesSubviews;
        keyboard.autoresizesSubviews = NO;
        keyboard.frame = CGRectMake(view.bounds.origin.x, box.origin.y,
                                    view.bounds.size.width, box.size.height);
        keyboard.autoresizesSubviews = autosizes;
        break;
    }
}


static CGSize sizeForInputMode(id layoutClass, SEL cmd, id inputMode, id screenTraits, long keyboardType) {
    CGSize size = originalSizeForInputMode(layoutClass, cmd, inputMode, screenTraits, keyboardType);
    if (!screenTraits) return size;

    SEL widthSel = sel_registerName("keyboardWidth");
    if (![screenTraits respondsToSelector:widthSel]) return size;

    SEL floatingSel = sel_registerName("isFloating");
    if ([screenTraits respondsToSelector:floatingSel] &&
        [[screenTraits valueForKey:@"isFloating"] boolValue]) return size;

    SEL splitSel = sel_registerName("isSplit");
    if ([screenTraits respondsToSelector:splitSel] &&
        [[screenTraits valueForKey:@"isSplit"] boolValue]) return size;

    double keyboardWidth = [[screenTraits valueForKey:@"keyboardWidth"] doubleValue];
    // keyboardSizeForInputMode returns the shared prototype UIKBTree frame (375pt design
    // width) instead of screenTraits.keyboardWidth. That leaves UIKeyboard narrower than
    // UIKeyboardLayoutStar (375 vs 390); tapping 123 then sets sizeDidChange and reloads
    // back to the initial keyplane. Align the reported size width to the screen traits so
    // native keyplane switching keeps its own geometry and does not reload.
    if (keyboardWidth > 100 && fabs(size.width - keyboardWidth) > 0.5)
        size.width = (CGFloat)keyboardWidth;
    return size;
}

static void installKeyboardSizeHook(void) {
    Class starClass = objc_lookUpClass("UIKeyboardLayoutStar");
    if (!starClass) return;
    SEL selector = sel_registerName("keyboardSizeForInputMode:screenTraits:keyboardType:");
    unsigned int count = 0;
    Method *methods = class_copyMethodList(object_getClass(starClass), &count);
    for (unsigned int i = 0; i < count; i++) {
        if (method_getName(methods[i]) != selector) continue;
        char *ret = method_copyReturnType(methods[i]);
        BOOL valid = ret && strncmp(ret, "{CGSize", 7) == 0 &&
                     method_getNumberOfArguments(methods[i]) == 5;
        if (ret) free(ret);
        if (valid && !originalSizeForInputMode) {
            originalSizeForInputMode = (void *)method_getImplementation(methods[i]);
            method_setImplementation(methods[i], (IMP)sizeForInputMode);
        }
    }
    free(methods);
}

__attribute__((constructor)) static void installKeyboardLayout(void) {
    dispatch_async(dispatch_get_main_queue(), ^{
        Class compat = objc_lookUpClass("_UIKBCompatInputView");
        automaticClass = objc_lookUpClass("UIKeyboardAutomatic");
        keyboardWindowClass = objc_lookUpClass("UIRemoteKeyboardWindow");
        SEL selector = @selector(layoutSubviews);
        Method method = class_getInstanceMethod(compat, selector);
        installKeyboardSizeHook();
        if (!automaticClass || !keyboardWindowClass || !method ||
            strcmp(method_getTypeEncoding(method), "v16@0:8")) return;

        originalLayout = (void *)method_getImplementation(method);
        IMP replacement = (IMP)layoutKeyboard;
        if (class_addMethod(compat, selector, replacement, method_getTypeEncoding(method))) return;
        if (method != class_getInstanceMethod(class_getSuperclass(compat), selector))
            method_setImplementation(method, replacement);
    });
}
