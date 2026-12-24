package dev.idroid.panel;

import android.content.Context;

/** Minimal offline-test stand-in for the production D27 device table. */
enum Device {
    IOS18("iPhone14,7-ios18", "iPhone 14", "iPhone", "iOS", "18.6.2", "22G100", "ios18", "24.6.0");
    final String model, name, kind, system, version, build, darwin;
    Device(String model, String name, String kind, String system, String version, String build,
           String subdirectory, String darwin) {
        this.model = model; this.name = name; this.kind = kind; this.system = system;
        this.version = version; this.build = build; this.darwin = darwin;
    }
    static Device current(Context c) { return IOS18; }
}
