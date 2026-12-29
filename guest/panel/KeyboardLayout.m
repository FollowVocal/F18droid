// SPDX-License-Identifier: GPL-3.0-or-later
#import <UIKit/UIKit.h>
#import <objc/runtime.h>
#include <math.h>
#include <string.h>

static Class automaticClass;
static Class keyboardWindowClass;
static void (*originalLayout)(id, SEL);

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

__attribute__((constructor)) static void installKeyboardLayout(void) {
    dispatch_async(dispatch_get_main_queue(), ^{
        Class compat = objc_lookUpClass("_UIKBCompatInputView");
        automaticClass = objc_lookUpClass("UIKeyboardAutomatic");
        keyboardWindowClass = objc_lookUpClass("UIRemoteKeyboardWindow");
        SEL selector = @selector(layoutSubviews);
        Method method = class_getInstanceMethod(compat, selector);
        if (!automaticClass || !keyboardWindowClass || !method ||
            strcmp(method_getTypeEncoding(method), "v16@0:8")) return;

        originalLayout = (void *)method_getImplementation(method);
        IMP replacement = (IMP)layoutKeyboard;
        if (class_addMethod(compat, selector, replacement, method_getTypeEncoding(method))) return;
        if (method != class_getInstanceMethod(class_getSuperclass(compat), selector))
            method_setImplementation(method, replacement);
    });
}
