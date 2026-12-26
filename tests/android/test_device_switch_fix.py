#!/usr/bin/env python3
"""R118-C-FIX static tests: device switching never probes the panel on the Android UI thread."""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "app/src/dev/idroid/panel"


def read(name):
    return (SRC / name).read_text(encoding="utf-8")


def method_body(source, signature):
    start = source.index(signature)
    brace = source.index("{", start)
    depth = 0
    for i in range(brace, len(source)):
        if source[i] == "{":
            depth += 1
        elif source[i] == "}":
            depth -= 1
            if depth == 0:
                return source[start:i + 1]
    raise AssertionError("unbalanced method " + signature)


def test_no_main_thread_switch():
    settings = read("SettingsActivity.java")
    body = method_body(settings, "private void switchDevice(Device d)")
    assert "Kernel.switchTo" not in body, "switchDevice must not call blocking Kernel.switchTo directly"
    assert "deviceSwitch.submit(" in body, "switchDevice must dispatch through DeviceSwitchCoordinator"
    assert "switchingDevice" in body, "rapid-tap guard missing"
    assert "isFinishing() || isDestroyed()" in body, "UI callback must honour Activity lifecycle"
    assert "outcome.ok" in body, "UI must distinguish success/failure"
    assert "R.string.settings_device_switch_failed" in body, "failure must be reported, not swallowed"
    assert "deviceSwitch.shutdown()" in method_body(settings, "@Override protected void onDestroy()"), \
        "onDestroy must cancel pending switch and shut worker down"
    assert "Executors.newSingleThreadExecutor" in settings, "worker must be a background single-thread executor"
    assert "new Handler(Looper.getMainLooper()).post(runnable)" in settings, "callback must return to main looper"
    assert "Kernel.switchTo(app, target, cancel::isCancelled)" in settings, "cancellation must reach Kernel"
    assert "StrictMode" not in settings, "must not disable StrictMode globally"


def test_kernel_off_main_thread_guard():
    kernel = read("Kernel.java")
    body = method_body(kernel, "static synchronized boolean switchTo(Context c, Device d, java.util.function.BooleanSupplier cancelled)")
    assert "Looper.myLooper() == android.os.Looper.getMainLooper()" in body
    assert "must run off the main thread" in body
    assert "cancelled == null" not in body and "cancelled.getAsBoolean()" in body
    assert "Device.select(c, target)" in body
    probe = method_body(kernel, "private static boolean panelAnswers()")
    assert "PanelProbe.answers(panelPort)" in probe
    assert "Socket" not in probe and "connect(" not in probe, "blocking socket code moved to PanelProbe"


def test_panel_probe_is_bounded_and_pure_java():
    probe = read("PanelProbe.java")
    assert "import android." not in probe, "PanelProbe must remain host-testable pure Java"
    assert "CONNECT_TIMEOUT_MS = 300" in probe and "READ_TIMEOUT_MS = 1000" in probe
    assert "setSoTimeout(READ_TIMEOUT_MS)" in probe
    assert "catch (IOException e)" in probe
    assert "NetworkOnMainThreadException" not in probe, "must not swallow StrictMode violations"
    assert "ByteOrder.LITTLE_ENDIAN" in probe, "panel power word is little-endian IDPW"
    link = read("PanelLink.java")
    assert "static final int POWER = 0x57504449;" in link and "POWER = 0x57504449;" in probe, \
        "PanelProbe.POWER must equal PanelLink.POWER (IDPW)"


def test_device_persistence_fails_loudly():
    device = read("Device.java")
    body = method_body(device, "static void select(Context c, Device d)")
    assert "throw new IllegalStateException" in body, "failed files/device write must not be swallowed"
    assert "current = picked" in body and body.index("throw new IllegalStateException") < body.index("current = picked")
    assert "forModel(saved)" in device and "unknown device" in device, "unknown device rejection retained"


def test_coordinator_is_single_flight_and_graceful():
    c = read("DeviceSwitchCoordinator.java")
    assert "compareAndSet(false, true)" in c, "single-flight guard missing"
    assert "shutdownNow" not in c, "onDestroy must allow a committed switch to finish persistence"
    assert "((ExecutorService) worker).shutdown()" in c
    assert "cancel()" in c and "isCancelled()" in c
    assert "new Outcome<>(target, false, false" in c, "exceptions become failure outcome, never success"
    assert "import android." not in c, "coscheduler must remain host-testable pure Java"


if __name__ == "__main__":
    for fn in (test_no_main_thread_switch, test_kernel_off_main_thread_guard,
               test_panel_probe_is_bounded_and_pure_java, test_device_persistence_fails_loudly,
               test_coordinator_is_single_flight_and_graceful):
        fn()
    print("test_device_switch_fix.py: PASS")