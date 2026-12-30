#!/usr/bin/env python3
"""R118-C-FIX-03 static tests: symmetric panel result semantics, off-main-thread switch, selection safety."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "app/src/dev/idroid/panel"
RES = ROOT / "app/res"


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
    assert "!outcome.cancelled" in body and "reportSwitchFailure(outcome)" in body, \
        "failure must be reported once, cancel must not show a failure toast"
    report = method_body(settings, "private void reportSwitchFailure(DeviceSwitchCoordinator.Outcome<Device> outcome)")
    for key in ("TIMEOUT", "PROTOCOL_ERROR", "CONNECTION_REFUSED", "IO_ERROR", "CANCELLED"):
        assert key in report, "typed failure mapping missing " + key
    for res in ("settings_device_switch_failed_panel_timeout",
                "settings_device_switch_failed_panel_protocol",
                "settings_device_switch_failed_panel_connection"):
        assert "R.string." + res in report, "missing specific failure message " + res
    assert report.count("Toast.makeText") == 2, "one toast on generic branch, one on specific branch"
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
    assert "firmwareSwitchGate.beginSwitch()" in body and "firmwareSwitchGate.endSwitch()" in body
    assert "switchLocked(c, target, cancelled)" in body
    locked = method_body(kernel, "private static boolean switchLocked(")
    assert "DeviceSwitchFlow.run(panelPort, target, cancelled, GUEST_EXIT_MS, backend)" in locked
    assert "Kernel.oldGuestExited(old)" in locked and "Device.select(c, t)" in locked
    assert "PanelProbe.probe(p, PanelProbe.POWER, cancel)" in locked
    assert "plan.alreadyRunning = () -> false" in kernel
    setup = read("SetupActivity.java")
    assert "deviceRows()" in method_body(setup, "private void welcome()")
    assert "deviceRows()" in method_body(setup, "private void firmware()")
    main = read("MainActivity.java")
    assert "Setup.needed(this)" in main and "SetupActivity.OPEN_FIRMWARE" in main


def test_panel_probe_is_bounded_and_pure_java():
    probe = read("PanelProbe.java")
    result = read("PanelProbeResult.java")
    flow = read("DeviceSwitchFlow.java")
    for name in ("RESPONDED", "PEER_DISCONNECTED", "TIMEOUT", "PROTOCOL_ERROR",
                 "CONNECTION_REFUSED", "IO_ERROR", "CANCELLED"):
        assert name in result, "PanelProbeResult missing " + name
    assert "return this == RESPONDED || this == PEER_DISCONNECTED;" in result, \
        "only RESPONDED or qualified PEER_DISCONNECTED may allow a switch"
    assert "import android." not in probe, "PanelProbe must remain host-testable pure Java"
    assert "CONNECT_TIMEOUT_MS = 300" in probe and "READ_TIMEOUT_MS = 1000" in probe
    assert "HEADER_BYTES = 16" in probe, "panel power header is the full 16-byte protocol frame"
    assert "setSoTimeout(READ_TIMEOUT_MS)" in probe
    assert "SocketTimeoutException" in probe and "ConnectException" in probe
    assert "catch (NetworkOnMainThreadException" not in probe and "catch (RuntimeException" not in probe, \
        "must not swallow StrictMode violations"
    assert "ByteOrder.LITTLE_ENDIAN" in probe, "panel power word is little-endian IDPW"
    assert "static boolean answers" not in probe, "boolean answers() API must be gone"
    assert "read == 0 ? PanelProbeResult.PEER_DISCONNECTED : PanelProbeResult.PROTOCOL_ERROR" in probe, \
        "only zero-byte EOF is PEER_DISCONNECTED; partial EOF is PROTOCOL_ERROR"
    link = read("PanelLink.java")
    assert "static final int POWER = 0x57504449;" in link and "POWER = 0x57504449;" in probe, \
        "PanelProbe.POWER must equal PanelLink.POWER (IDPW)"
    body = method_body(flow, "static boolean run(int port, Device target, BooleanSupplier cancelled,")
    stop = body.index("backend.stopOldGuest()")
    gate = body.index("while (!backend.oldGuestExited())")
    select = body.index("backend.select(target)")
    assert stop < gate < select, "exit gate must be after stop and before select"
    assert "probe.allowsDeviceSwitch()" not in body
    assert "if (isCancelled(cancelled)) return false;" in body
    assert "POLL_MS = 50" in flow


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
    assert "PanelProbeException" in c and ".result" in c, "typed probe failure must reach UI outcome"
    assert "final PanelProbeResult probeResult" in c
    assert "import android." not in c, "coordinator must remain host-testable pure Java"


def test_failure_messages_present_in_resources():
    for rel in ("values/strings.xml", "values-zh/strings.xml", "values-b+zh+Hant/strings.xml"):
        text = (RES / rel).read_text(encoding="utf-8")
        for name in ("settings_device_switch_failed_panel_timeout",
                     "settings_device_switch_failed_panel_protocol",
                     "settings_device_switch_failed_panel_connection"):
            assert ('name="%s"' % name) in text, "%s missing %s" % (rel, name)
    zh = (RES / "values-zh/strings.xml").read_text(encoding="utf-8")
    assert "设备切换失败，请检查宿主服务。" in zh
    assert "设备切换失败，Panel 响应无效。" in zh
    assert "设备切换失败，请检查 Panel 连接。" in zh


if __name__ == "__main__":
    for fn in (test_no_main_thread_switch, test_kernel_off_main_thread_guard,
               test_panel_probe_is_bounded_and_pure_java, test_device_persistence_fails_loudly,
               test_coordinator_is_single_flight_and_graceful, test_failure_messages_present_in_resources):
        fn()
    print("test_device_switch_fix.py: PASS")