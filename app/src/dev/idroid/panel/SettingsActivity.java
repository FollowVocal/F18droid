// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.Executors;

/**
 * The app's settings: what the launcher's shortcut opens (a long press on the app's icon,
 * res/xml/shortcuts.xml). Reporting a problem on the F18droid GitHub issue tracker, about
 * the app and its upstream attribution, and the licenses. No update checker is included.
 * own (AndroidManifest.xml), so that opening it leaves iOS's where it is.
 */
public final class SettingsActivity extends Activity {
    private enum Page { MAIN, DEVICE, DISPLAY, CONTROLS, DESKTOP, ADVANCED, ABOUT, LICENSES, TEXT }

    private Ui ui;
    private int WHITE, GREY, GREEN, RED;  // the palette (Ui), under the names the code reads
    static final String SOURCE = AppInfo.SOURCE;

    private Page page = Page.MAIN;
    private String textAsset;  // the TEXT page's: an asset of the APK (the licenses)
    private String hint;       // a choice just made, said under the card it belongs to
    private TextView back, title;
    private LinearLayout body;
    private ScrollView scroll;
    private TextView logsDetail;
    private final BootDiagnostics diagnostics = new BootDiagnostics();
    private AlertDialog crashes;
    /** Serializes and runs device switches off the UI thread; see DeviceSwitchCoordinator. */
    private DeviceSwitchCoordinator<Device> deviceSwitch;
    private boolean switchingDevice;

    @Override protected void onStart() {
        super.onStart();
        diagnostics.resume();
    }

    @Override protected void onStop() {
        diagnostics.pause();
        if (crashes != null) crashes.dismiss();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (deviceSwitch != null) deviceSwitch.shutdown();
        super.onDestroy();
    }
    private boolean collecting;

    @Override
    protected void onActivityResult(int request, int result, android.content.Intent data) {
        super.onActivityResult(request, result, data);
        InstallActivity.picked(this, request, result, data);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != MicLink.REQUEST) return;
        boolean granted = results.length != 0 &&
                results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (granted) MicLink.toggle(this, true);
        render();
        if (!granted) {
            // Denial (including "don't ask again") leaves silent video recording intact:
            // no FIFO is prepared, no Microphone device is put in the Camera profile.
            Dialogs.builder(this)
                    .setTitle(R.string.settings_microphone)
                    .setMessage(R.string.settings_microphone_denied)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.settings_microphone_settings, (d, w) -> {
                        try {
                            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    android.net.Uri.parse("package:" + getPackageName())));
                        } catch (android.content.ActivityNotFoundException ignored) {}
                    })
                    .show();
        }
    }

    @Override
    protected void onCreate(Bundle saved) {
        Ui.applyTheme(this);
        Ui.applyIcon(this);
        super.onCreate(saved);
        final android.content.Context app = getApplicationContext();
        deviceSwitch = new DeviceSwitchCoordinator<>(
                Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "device-switch");
                    t.setDaemon(true);
                    return t;
                }),
                runnable -> new Handler(Looper.getMainLooper()).post(runnable),
                (target, cancel) -> Kernel.switchTo(app, target, cancel::isCancelled));
        WindowBrightness.apply(this);
        ui = new Ui(this);
        WHITE = ui.textPrimary;
        GREY = ui.textSecondary;
        GREEN = ui.ok;
        RED = ui.error;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        root.setFitsSystemWindows(true);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(12), dp(16), dp(4));
        back = new TextView(this);
        back.setText("‹");
        back.setTextSize(34);
        back.setTextColor(GREEN);
        back.setPadding(dp(8), 0, dp(12), dp(4));
        back.setContentDescription(getString(R.string.back));
        back.setOnClickListener(v -> goBack());
        bar.addView(back);
        title = new TextView(this);
        title.setTextSize(28);
        title.setTextColor(WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(title);
        root.addView(bar);

        scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(24));
        scroll.addView(body);
        ui.column(body);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        if (saved != null) {
            try {
                page = Page.valueOf(saved.getString("page", Page.MAIN.name()));
            } catch (IllegalArgumentException e) {  // a page this build no longer has
                page = Page.MAIN;
            }
            textAsset = saved.getString("text");
        }
        if (Build.VERSION.SDK_INT >= 33) takeBack();
        render();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("page", page.name());
        out.putString("text", textAsset);
    }

    @android.annotation.TargetApi(33)
    private void takeBack() {
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::goBack);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {  // before Android 13
        goBack();
    }

    private void goBack() {
        switch (page) {
            case MAIN: finish(); return;
            case TEXT: go(Page.LICENSES); return;
            case LICENSES: go(Page.ABOUT); return;
            default: go(Page.MAIN);
        }
    }

    private void go(Page p) {
        page = p;
        hint = null;  // a choice's note belongs to the page it was made on
        render();
        scroll.scrollTo(0, 0);
    }

    private void render() {
        if (isFinishing() || isDestroyed()) return;  // a preference change can outlive the page
        body.removeAllViews();
        logsDetail = null;
        switch (page) {
            case MAIN: main(); break;
            case DEVICE: devicePage(); break;
            case DISPLAY: displayPage(); break;
            case CONTROLS: controlsPage(); break;
            case DESKTOP: desktopPage(); break;
            case ADVANCED: advancedPage(); break;
            case ABOUT: about(); break;
            case LICENSES: licenses(); break;
            case TEXT: text(); break;
        }
    }

    // ---- the pages ----

    /** The categories, a page each: a control has one home, on the page of what it is for. */
    private void main() {
        title.setText(R.string.settings_title);
        Device current = Device.current(this);
        LinearLayout g = group(null);
        ui.row(g, getString(R.string.settings_device),
                current.name + " · " + current.system + " " + current.version,
                v -> go(Page.DEVICE));
        ui.row(g, getString(R.string.settings_cat_display), getString(R.string.settings_display_summary),
                v -> go(Page.DISPLAY));
        ui.row(g, getString(R.string.settings_cat_controls), getString(R.string.settings_controls_summary),
                v -> go(Page.CONTROLS));
        ui.row(g, getString(R.string.settings_connectivity), getString(R.string.settings_connectivity_summary),
                v -> startActivity(new Intent(this, ConnectivityActivity.class)));
        ui.row(g, getString(R.string.settings_storage), getString(R.string.settings_storage_summary),
                v -> startActivity(new Intent(this, StorageActivity.class)));
        ui.row(g, getString(R.string.settings_cat_desktop), getString(R.string.settings_desktop_summary),
                v -> go(Page.DESKTOP));
        ui.row(g, getString(R.string.settings_cat_advanced), getString(R.string.settings_advanced_summary),
                v -> go(Page.ADVANCED));
        ui.row(g, getString(R.string.settings_about), getString(R.string.settings_version, version()),
                v -> go(Page.ABOUT));
    }

    /** The device, its guest system and what may be installed or deleted. */
    private void devicePage() {
        title.setText(R.string.settings_device);
        Device current = Device.current(this);
        LinearLayout g = group(getString(R.string.settings_device_info));
        row(g, getString(R.string.settings_device_guest),
                current.name + " · " + current.system + " " + current.version, null);
        row(g, getString(R.string.settings_device_model),
                current.build + " · " + current.model + " · Darwin " + current.darwin, null);
        String runtime = Setup.needed(this) ? getString(R.string.settings_device_runtime_setup)
                : Kernel.hasFirmware(this) ? getString(R.string.settings_device_runtime_ready)
                : getString(R.string.settings_device_runtime_no_firmware);
        row(g, getString(R.string.settings_device_runtime), runtime, null);

        LinearLayout pick = group(getString(R.string.settings_device_guest));
        for (Device option : Device.listed()) {
            boolean active = option == current;
            row(pick, option.displayName(), active ? current.system + " " + current.version : "",
                    active ? null : v -> switchDevice(option));
        }

        boolean installed = current.installed(this);
        g = group(getString(R.string.settings_device_management));
        if (installed)
            row(g, getString(R.string.settings_delete_system), getString(R.string.settings_delete_system_detail),
                    v -> deleteSystem());
        if (!deleting && Kernel.trash(this).exists())
            finishDeleting(null);  // what a deletion the app was ended in left
        if (current.ios()) {
            row(g, getString(R.string.settings_service_manager), getString(R.string.settings_service_manager_detail),
                    v -> startActivity(new Intent(this, ServiceManagerActivity.class)));
        }

        if (current.ios()) {
            g = group(getString(R.string.settings_guest_manage));
            row(g, getString(R.string.ipa_pick), getString(R.string.ipa_pick_detail, current.system),
                    v -> InstallActivity.pick(this));
            row(g, getString(R.string.share_install), getString(R.string.share_detail),
                    v -> Installer.manageHelper(this, current));
            row(g, getString(R.string.ipa_history), getString(R.string.ipa_history_detail),
                    v -> { Installer.recover(this); InstallHistory.show(this); });
            row(g, getString(R.string.net_check), getString(R.string.net_check_detail),
                    v -> NetworkCheck.show(this, current));
        }
    }

    /** Resolution, refresh rate, brightness, FPS overlay and GPU options. */
    private void displayPage() {
        title.setText(R.string.settings_cat_display);
        Device current = Device.current(this);
        if (current.ios()) {
            android.content.SharedPreferences prefs = getSharedPreferences(PhoneDisplay.PREFS, MODE_PRIVATE);
            PhoneDisplay display = Device.phoneDisplay(this,
                    prefs.getInt(PhoneDisplay.WIDTH, Device.displayDefaultPoints(this)),
                    prefs.getInt(PhoneDisplay.SCALE, 3));
            LinearLayout screen = group(getString(R.string.settings_display_screen));
            DisplayMode.Mode displayMode = DisplaySetting.load(this);
            row(screen, getString(R.string.settings_display_mode), displayModeLabel(displayMode),
                    v -> chooseDisplayMode());
            row(screen, getString(R.string.phone_zoom), getString(R.string.phone_points, display.points),
                    v -> chooseDisplay(prefs, display, true));
            row(screen, getString(R.string.phone_quality), qualityLabel(display),
                    v -> chooseDisplay(prefs, display, false));
            // The default is worth knowing only while these still are; a choice just made says what it takes.
            ui.footer(screen, hint != null ? hint : getString(R.string.display_next_boot));
            ui.switchRow(group(null), getString(R.string.phone_pixel_perfect),
                    getString(R.string.phone_pixel_perfect_detail),
                    prefs.getBoolean(PhoneDisplay.PIXEL_PERFECT, false),
                    (button, checked) -> prefs.edit().putBoolean(PhoneDisplay.PIXEL_PERFECT, checked).apply());
            LinearLayout restore = group(null);
            row(restore, getString(R.string.settings_restore_display_defaults),
                    getString(R.string.settings_restore_display_defaults_detail),
                    v -> confirmRestoreDisplayDefaults());
        }

        LinearLayout rate = group(null);
        Gpu.RefreshMode refresh = Gpu.RefreshMode.current(this);
        ui.row(rate, getString(R.string.settings_refresh), getString(refresh.detail),
                R.string.settings_refresh_help, v -> chooseRefreshMode(refresh));
        ui.footer(rate, current.words(getString(R.string.display_next_boot)));

        LinearLayout fps = group(null);
        ui.switchRow(fps, getString(R.string.settings_ios_fps),
                getString(R.string.settings_ios_fps_detail), Ui.showIosFps(this),
                (button, checked) -> getSharedPreferences(Ui.PREFS, MODE_PRIVATE).edit()
                        .putBoolean(Ui.SHOW_IOS_FPS, checked).apply());
        ui.footer(fps, getString(R.string.settings_ios_fps_drag_hint));

        LinearLayout brightnessGroup = group(getString(R.string.panel_brightness));
        android.widget.SeekBar brightness = new android.widget.SeekBar(this);
        android.widget.Switch follow = WindowBrightness.controls(this, null, brightness);
        follow.setText(null);
        ui.controlRow(brightnessGroup, getString(R.string.panel_brightness_follow), null, follow, null);
        LinearLayout.LayoutParams bar = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        bar.leftMargin = bar.rightMargin = dp(16);
        bar.bottomMargin = dp(12);
        brightnessGroup.addView(brightness, bar);

        LinearLayout gpu = group(getString(R.string.settings_display_graphics));
        GpuInitPolicy.DriverMode selectedDriver = Gpu.driverMode(this);
        ui.row(gpu, getString(R.string.settings_gpu_driver),
                gpuDriverDetail(selectedDriver, Gpu.lastLoaded(this)),
                R.string.settings_gpu_driver_help, v -> chooseGpuDriver(selectedDriver));
        if (Gpu.turnipSupported(this)) {
            Gpu.TurnipMode mode = Gpu.TurnipMode.current(this);
            ui.row(gpu, getString(R.string.settings_turnip_mode),
                    getString(R.string.settings_turnip_detail, getString(mode.label)),
                    R.string.settings_turnip_help, v -> chooseTurnipMode(mode));
        }
        String gpuNote = getString(R.string.settings_gpu_driver_device, gpuFamilyLabel());
        if (!Gpu.turnipSupported(this))
            gpuNote += "\n" + getString(R.string.settings_gpu_driver_turnip_unavailable);
        ui.footer(gpu, current.words(getString(R.string.settings_gpu_driver_hint)) + "\n" + gpuNote);
        LinearLayout diag = group(null);
        row(diag, getString(R.string.settings_gpu_diag), getString(R.string.settings_gpu_diag_detail),
                v -> diagnostics.show(this));
    }

    /** Android navigation, guest quick actions, input-related options and log export. */
    private void controlsPage() {
        title.setText(R.string.settings_cat_controls);
        Device current = Device.current(this);
        if (current.ios()) {
            LinearLayout guest = group(getString(R.string.settings_controls_guest));
            row(guest, getString(R.string.nav_title), getString(R.string.nav_detail), v -> {
                startActivity(new android.content.Intent(this, MainActivity.class)
                        .setAction(GuestQuickActions.action(this))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP));
            });
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            ui.switchRow(guest, getString(R.string.nav_button), getString(R.string.nav_button_detail),
                    prefs.getBoolean(QuickButton.ENABLED, false),
                    (button, checked) -> prefs.edit().putBoolean(QuickButton.ENABLED, checked).apply());
            if (current == Device.IPHONE16PRO) {
                ui.switchRow(guest, getString(R.string.side_key), getString(R.string.side_key_detail),
                        prefs.getBoolean("side_key_action", false),
                        (button, checked) -> prefs.edit().putBoolean("side_key_action", checked).apply());
            }
            boolean cameraOn = prefs.getBoolean(CameraLink.ENABLED, true);
            ui.switchRow(guest, getString(R.string.settings_camera),
                    getString(R.string.settings_camera_detail) + "\n" + getString(CameraControl.state(this)),
                    cameraOn, (button, checked) -> {
                        if (CameraControl.setEnabled(this, checked)) render();
                        else android.widget.Toast.makeText(this, R.string.settings_camera_save_failed, android.widget.Toast.LENGTH_SHORT).show();
                    });
            ui.switchRow(guest, getString(R.string.settings_camera_gallery_sync),
                    getString(R.string.settings_camera_gallery_sync_detail),
                    prefs.getBoolean(CameraLink.GALLERY_SYNC, true),
                    (button, checked) -> prefs.edit().putBoolean(CameraLink.GALLERY_SYNC, checked).apply());
            // R117.7: opt-in microphone capture for Camera.app videos. Permission is requested
            // here, never silently; enabling applies on the next iOS start when MicLink prepares
            // its FIFOs and fwprep adds the Microphone device to the Camera profile.
            ui.switchRow(guest, getString(R.string.settings_microphone),
                    getString(R.string.settings_microphone_detail),
                    MicLink.optedIn(this) && MicLink.enabled(this),
                    (button, checked) -> {
                        MicLink.toggle(this, checked);
                        render();
                    });
            row(guest, getString(R.string.clip_title), getString(R.string.clip_detail), v -> GuestClipboard.menu(this));
        }

        LinearLayout android = group(getString(R.string.settings_controls_android));
        if (current.ios() && Build.VERSION.SDK_INT >= 30) {
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            boolean on = prefs.getBoolean(MainActivity.NAV_BAR, false);
            ui.switchRow(android, getString(R.string.settings_nav_bar),
                    getString(on ? R.string.settings_nav_bar_on : R.string.settings_nav_bar_off), on,
                    (button, checked) -> {
                        prefs.edit().putBoolean(MainActivity.NAV_BAR, checked).apply();
                        button.post(this::render);
                    });
        }
        if (current.ios() && MainActivity.hasPip(this)) {
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            boolean on = prefs.getBoolean(MainActivity.PIP, false);
            ui.switchRow(android, getString(R.string.settings_pip),
                    getString(on ? R.string.settings_pip_on : R.string.settings_pip_off, current.words(current.kind)), on,
                    (button, checked) -> {
                        prefs.edit().putBoolean(MainActivity.PIP, checked).apply();
                        button.post(this::render);  // (not inside the switch's own callback)
                    });
        }

        LinearLayout input = group(getString(R.string.settings_controls_input));
        row(input, getString(R.string.settings_touch_diag), getString(R.string.settings_touch_diag_detail),
                v -> diagnostics.show(this));
        logsDetail = ui.row(input, getString(R.string.settings_input_log_export),
                getString(R.string.settings_input_log_export_detail),
                R.string.settings_logs_help, v -> shareLogs());
        if (collecting) logsDetail.setText(R.string.logs_collecting);
        ui.footer(input, getString(R.string.settings_controls_input_note));
    }

    /** F18droid's appearance and home-screen settings. */
    private void desktopPage() {
        title.setText(R.string.settings_cat_desktop);
        android.content.SharedPreferences appearance = getSharedPreferences(Ui.PREFS, MODE_PRIVATE);
        LinearLayout look = group(getString(R.string.settings_appearance));
        ui.switchRow(look, getString(R.string.settings_anime_icon),
                getString(R.string.settings_anime_icon_detail), Ui.animeIcon(this),
                (button, checked) -> {
                    appearance.edit().putBoolean(Ui.ANIME_ICON, checked).apply();
                    Ui.applyIcon(this);
                    button.post(() -> android.widget.Toast.makeText(this,
                            R.string.settings_icon_changed, android.widget.Toast.LENGTH_SHORT).show());
                });
        ui.switchRow(look, getString(R.string.settings_light_green),
                getString(R.string.settings_light_green_detail), Ui.lightTheme(this),
                (button, checked) -> {
                    appearance.edit().putBoolean(Ui.THEME_LIGHT_GREEN, checked).apply();
                    button.post(this::recreate);
                });
        ui.footer(look, getString(R.string.settings_desktop_note));
    }

    /** Advanced/experimental graphics entry, diagnostics and debug logs. */
    private void advancedPage() {
        title.setText(R.string.settings_cat_advanced);
        LinearLayout graphics = group(null);
        row(graphics, getString(R.string.settings_advanced_gpu_link),
                getString(R.string.settings_advanced_gpu_link_detail), v -> go(Page.DISPLAY));
        LinearLayout g = group(getString(R.string.settings_developer_diagnostics));
        row(g, getString(R.string.settings_log_management), getString(R.string.settings_log_management_detail),
                v -> startActivity(new Intent(this, LogCenterActivity.class)));
        logsDetail = ui.row(g, getString(R.string.settings_logs), getString(R.string.settings_logs_detail),
                R.string.settings_logs_help, v -> shareLogs());
        if (collecting) logsDetail.setText(R.string.logs_collecting);
        row(g, getString(R.string.diag_title), getString(R.string.settings_diag_detail), v -> diagnostics.show(this));
        row(g, getString(R.string.exit_title), getString(R.string.exit_detail), v -> ExitReport.preview(this));
        if (Device.current(this).ios())
            row(g, getString(R.string.crashes_title), getString(R.string.crashes_detail), v -> showCrashes());
        ui.footer(g, getString(R.string.settings_advanced_note));
    }

    private void chooseRefreshMode(Gpu.RefreshMode current) {
        Gpu.RefreshMode[] modes = Gpu.RefreshMode.values();
        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++) labels[i] = getString(modes[i].label);
        ui.choose(getString(R.string.settings_refresh), labels, current.ordinal(), which -> {
            modes[which].save(this);
            render();
        });
    }

    private void chooseTurnipMode(Gpu.TurnipMode current) {
        Gpu.TurnipMode[] modes = Gpu.TurnipMode.values();
        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++) labels[i] = getString(modes[i].label);
        ui.choose(getString(R.string.settings_turnip_mode), labels, current.ordinal(), which -> {
            modes[which].save(this);
            render();
        });
    }

    private String gpuDriverLabel(String id) {
        if ("system".equals(id)) return getString(R.string.settings_gpu_driver_system);
        if ("turnip".equals(id)) return getString(R.string.settings_gpu_driver_turnip);
        if ("panvk".equals(id)) return getString(R.string.settings_gpu_driver_panvk);
        return id;
    }

    private String gpuModeLabel(GpuInitPolicy.DriverMode mode) {
        switch (mode) {
            case SYSTEM: return getString(R.string.settings_gpu_driver_system);
            case TURNIP: return getString(R.string.settings_gpu_driver_turnip);
            case PANVK: return getString(R.string.settings_gpu_driver_panvk);
            default: return getString(R.string.settings_gpu_driver_auto);
        }
    }

    private String gpuFamilyLabel() {
        String family = Gpu.gpuFamily();
        if ("adreno".equals(family)) return getString(R.string.settings_gpu_driver_family_adreno);
        if ("mali".equals(family)) return getString(R.string.settings_gpu_driver_family_mali);
        return getString(R.string.settings_gpu_driver_family_other);
    }

    private String gpuDriverDetail(GpuInitPolicy.DriverMode selected, Gpu.LoadedDriver loaded) {
        String last;
        if (loaded == null) {
            last = getString(R.string.settings_gpu_driver_none);
        } else {
            String label = gpuDriverLabel(loaded.driver);
            if ("small".equals(loaded.mode))
                label += " (" + getString(R.string.settings_gpu_driver_mode_small) + ")";
            else if ("adapt".equals(loaded.mode))
                label += " (" + getString(R.string.settings_gpu_driver_mode_adapt) + ")";
            last = getString(loaded.current
                    ? R.string.settings_gpu_driver_last : R.string.settings_gpu_driver_stale, label);
        }
        String detail = gpuModeLabel(selected) + "\n" + last;
        if (selected == GpuInitPolicy.DriverMode.TURNIP && loaded != null && loaded.current
                && "system".equals(loaded.driver))
            detail += "\n" + getString(R.string.settings_gpu_driver_fallback);
        return detail;
    }

    private void chooseGpuDriver(GpuInitPolicy.DriverMode current) {
        java.util.List<GpuInitPolicy.DriverMode> modes = new java.util.ArrayList<>();
        modes.add(GpuInitPolicy.DriverMode.AUTO);
        modes.add(GpuInitPolicy.DriverMode.SYSTEM);
        if (Gpu.turnipSupported(this)) modes.add(GpuInitPolicy.DriverMode.TURNIP);
        if (Gpu.panvkSupported(this)) modes.add(GpuInitPolicy.DriverMode.PANVK);
        String[] labels = new String[modes.size()];
        for (int i = 0; i < modes.size(); i++) labels[i] = gpuModeLabel(modes.get(i));
        int checked = modes.indexOf(current);
        ui.choose(getString(R.string.settings_gpu_driver), labels, checked < 0 ? 0 : checked, which -> {
            Gpu.saveDriverMode(this, modes.get(which));
            render();
        });
    }

    /** Whether a system is being deleted (deleteSystem), on the main thread. */
    private static boolean deleting;

    /**
     * Switches the active guest target after stopping the old one, then refreshes this page.
     * The blocking stop and panel probe run on DeviceSwitchCoordinator's worker thread (never
     * the UI thread); the result comes back on the main looper and only then is the page
     * refreshed. Rapid taps are rejected while a switch is in flight, and a failed or
     * cancelled switch reports an error and does not pretend the target was saved.
     */
    private void switchDevice(Device d) {
        if (deleting || switchingDevice || deviceSwitch == null) return;
        if (d == null || d == Device.current(this)) return;
        if (DownloadService.running()) {
            android.widget.Toast.makeText(this, R.string.settings_device_busy, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        switchingDevice = true;
        boolean submitted = deviceSwitch.submit(d, outcome -> {
            switchingDevice = false;
            if (isFinishing() || isDestroyed()) return;
            if (outcome.ok) {
                MainActivity.openSelectedDevice(getApplicationContext(), !Kernel.hasFirmware(this));
                finish();
                return;
            }
            if (!outcome.cancelled) reportSwitchFailure(outcome);
            render();
        });
        if (!submitted) switchingDevice = false;
    }

    /** One toast for one failed switch, chosen from the typed panel probe result. */
    private void reportSwitchFailure(DeviceSwitchCoordinator.Outcome<Device> outcome) {
        PanelProbeResult probe = outcome.probeResult;
        if (probe == PanelProbeResult.CANCELLED) return;
        final int message;
        if (probe == PanelProbeResult.TIMEOUT) {
            message = R.string.settings_device_switch_failed_panel_timeout;
        } else if (probe == PanelProbeResult.PROTOCOL_ERROR) {
            message = R.string.settings_device_switch_failed_panel_protocol;
        } else if (probe == PanelProbeResult.CONNECTION_REFUSED || probe == PanelProbeResult.IO_ERROR) {
            message = R.string.settings_device_switch_failed_panel_connection;
        } else {
            android.widget.Toast.makeText(this,
                    getString(R.string.settings_device_switch_failed, String.valueOf(outcome.error)),
                    android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
    }

    /**
     * A device's system deleted, to free its storage (tiann/iDroid#1291): one of those
     * installed, after asking, since its apps and data go with it. Not while a firmware is
     * downloaded or installed, as for a switch.
     */
    private void deleteSystem() {
        if (deleting) return;
        if (DownloadService.running()) {
            android.widget.Toast.makeText(this, R.string.settings_device_busy, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        confirmDelete(Device.current(this));
    }

    private void confirmDelete(Device d) {
        boolean now = d == Device.current(this);
        Dialogs.danger(Dialogs.builder(this)
                .setTitle(getString(R.string.settings_delete_system_confirm, d.system, d.name))
                .setMessage(getString(R.string.settings_delete_system_confirm_detail, d.name)
                        + (now ? "\n\n" + getString(R.string.settings_delete_system_running, d.name) : ""))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.settings_delete_system_delete, (dialog, which) -> {
                    if (DownloadService.running() || deleting) return;
                    deleting = true;
                    final android.content.Context app = getApplicationContext();
                    new Thread(() -> {
                        boolean moved = Kernel.deleteSystem(app, d);
                        runOnUiThread(() -> {
                            if (now) {
                                // As after a switch: the app opens again, at the guide's firmware step.
                                startActivity(new android.content.Intent(app, MainActivity.class)
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                                | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK));
                                finish();
                            } else if (!isFinishing() && !isDestroyed()) {
                                render();
                            }
                            deleting = false;
                            finishDeleting(moved ? null : app.getString(R.string.settings_delete_system_failed));
                        });
                    }, "delete system").start();
                })
                .show());
    }

    /**
     * Frees what Kernel.deleteSystem moved aside, in the background (some gigabytes of
     * files take a while), and says how much when it is done; `failed`, if not null, is said instead.
     */
    private void finishDeleting(String failed) {
        deleting = true;
        final android.content.Context app = getApplicationContext();
        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(() -> {
            long before = Setup.freeStorage(app);
            boolean gone = Kernel.finishDeleting(app);
            long freed = Math.max(0, Setup.freeStorage(app) - before);
            main.post(() -> {
                deleting = false;
                String said = failed != null ? failed
                        : gone ? app.getString(R.string.settings_delete_system_done, Setup.bytes(freed))
                        : app.getString(R.string.settings_delete_system_failed);
                android.widget.Toast.makeText(app, said, android.widget.Toast.LENGTH_LONG).show();
            });
        }, "delete system files").start();
    }

    private String qualityLabel(PhoneDisplay mode) {
        return mode.quality == PhoneDisplay.AUTO ? getString(R.string.phone_quality_auto)
                : mode.scale + "× · " + mode.mode();
    }

    private String displayModeLabel(DisplayMode.Mode mode) {
        switch (mode) {
            case FIT: return getString(R.string.display_mode_fit);
            case FILL: return getString(R.string.display_mode_fill);
            case NATIVE: return getString(R.string.display_mode_native);
            case AUTO:
            default: return getString(R.string.display_mode_auto);
        }
    }

    private void chooseDisplayMode() {
        DisplayMode.Mode[] modes = DisplayMode.Mode.values();
        DisplayMode.Mode current = DisplaySetting.load(this);
        String[] labels = new String[modes.length];
        int checked = 0;
        for (int i = 0; i < modes.length; i++) {
            labels[i] = displayModeLabel(modes[i]);
            if (modes[i] == current) checked = i;
        }
        ui.choose(getString(R.string.settings_display_mode), labels, checked, which -> {
            DisplaySetting.save(this, modes[which]);
            hint = getString(R.string.display_mode_hint);
            render();
        });
    }

    private void chooseDisplay(android.content.SharedPreferences prefs, PhoneDisplay current, boolean zoom) {
        int[] choices = zoom ? Device.current(this).displayProfile().widths
                : new int[]{2, 3, PhoneDisplay.AUTO};
        String[] labels = new String[choices.length];
        int checked = 0;
        for (int i = 0; i < choices.length; i++) {
            int n = choices[i];
            if (n == (zoom ? current.points : current.quality)) checked = i;
            labels[i] = zoom ? getString(R.string.phone_points, n)
                    : qualityLabel(Device.phoneDisplay(this, current.points, n));
        }
        ui.choose(getString(zoom ? R.string.phone_zoom : R.string.phone_quality), labels, checked, which -> {
            prefs.edit().putInt(zoom ? PhoneDisplay.WIDTH : PhoneDisplay.SCALE, choices[which]).apply();
            hint = getString(R.string.phone_next_boot);
            render();
        });
    }

    private void confirmRestoreDisplayDefaults() {
        Dialogs.builder(this)
                .setTitle(R.string.settings_restore_display_title)
                .setMessage(R.string.settings_restore_display_message)
                .setNegativeButton(R.string.settings_restore_display_cancel, null)
                .setPositiveButton(R.string.settings_restore_display_restore,
                        (dialog, which) -> restoreDisplayDefaults())
                .show();
    }

    private void restoreDisplayDefaults() {
        DisplayDefaults.restore(this);
        hint = getString(R.string.settings_restore_display_done);
        render();  // show the restored Auto / 390 pt / Auto / pixel-perfect off at once
    }

    private void about() {
        title.setText(R.string.settings_about);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setGravity(Gravity.CENTER_HORIZONTAL);
        head.setPadding(0, dp(16), 0, dp(8));
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        head.addView(icon, new LinearLayout.LayoutParams(dp(88), dp(88)));
        CharSequence labelText;
        try { labelText = getPackageManager().getApplicationLabel(getApplicationInfo()); }
        catch (RuntimeException e) { labelText = "F18droid"; }
        TextView name = label(head, labelText, 24, WHITE);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setPadding(0, dp(10), 0, 0);
        name.setGravity(Gravity.CENTER_HORIZONTAL);
        label(head, getString(R.string.settings_version, version()), 14, GREY).setGravity(Gravity.CENTER_HORIZONTAL);
        body.addView(head);

        paragraph(getString(R.string.about_body));
        LinearLayout g = group(null);
        row(g, getString(R.string.about_source), "github.com/" + AppInfo.UPSTREAM_REPO, v -> AppInfo.open(this, AppInfo.SOURCE));
        row(g, getString(R.string.about_feedback), getString(R.string.about_feedback_detail),
                v -> AppInfo.open(this, AppInfo.FEEDBACK_URL));
        logsDetail = ui.row(g, getString(R.string.settings_logs), getString(R.string.settings_logs_detail),
                R.string.settings_logs_help, v -> shareLogs());
        if (collecting) logsDetail.setText(R.string.logs_collecting);
        row(g, getString(R.string.settings_licenses), null, v -> go(Page.LICENSES));
        paragraph(getString(R.string.about_firmware));
        paragraph(getString(R.string.about_trademark));
    }

    private void licenses() {
        title.setText(R.string.settings_licenses);
        paragraph(getString(R.string.licenses_body));
        LinearLayout g = group(null);
        row(g, getString(R.string.licenses_gpl), "GPL-3.0-or-later", v -> showText("LICENSE"));
        if (hasAsset("NOTICES.txt"))
            row(g, getString(R.string.licenses_notices), null, v -> showText("NOTICES.txt"));

        g = group(getString(R.string.licenses_components));
        row(g, "reims-vgpu", "GPL-2.0-or-later OR LGPL-3.0-or-later",
                v -> AppInfo.open(this, "https://github.com/steelbrain/reims-vgpu"));
        row(g, "metal2vulkan", "GPL-2.0-or-later OR LGPL-3.0-or-later",
                v -> AppInfo.open(this, "https://github.com/steelbrain/metal2vulkan"));
        row(g, "go-apfs", "Apache-2.0", v -> AppInfo.open(this, "https://github.com/blacktop/go-apfs"));
        row(g, "lzfse-cgo (LZFSE)", "MIT, BSD-3-Clause", v -> AppInfo.open(this, "https://github.com/blacktop/lzfse-cgo"));
        row(g, "go-plist", "BSD", v -> AppInfo.open(this, "https://github.com/blacktop/go-plist"));
        row(g, "golang-lru", "MPL-2.0", v -> AppInfo.open(this, "https://github.com/hashicorp/golang-lru"));
        row(g, "Go", "BSD-3-Clause", v -> AppInfo.open(this, "https://go.dev/LICENSE"));
        row(g, getString(R.string.licenses_robot), "CC BY 3.0",
                v -> AppInfo.open(this, "https://developer.android.com/distribute/marketing-tools/brand-guidelines"));
    }

    private void showText(String asset) {
        textAsset = asset;
        go(Page.TEXT);
    }

    private void text() {
        title.setText("LICENSE".equals(textAsset) ? R.string.licenses_gpl : R.string.licenses_notices);
        TextView t = label(body, reflow(readAsset(textAsset)), 13, WHITE);
        t.setTextIsSelectable(true);
    }

    /**
     * A license file's lines, broken for a terminal's 80 columns, made into paragraphs that the
     * screen breaks: a line goes on the one before it unless it is blank, or indented (a
     * paragraph's or a section's start), or the one before is blank or a part's heading
     * ("== name", scripts/build-apk.sh).
     */
    static String reflow(String text) {
        StringBuilder out = new StringBuilder();
        String before = "";
        for (String line : text.replace("\r\n", "\n").split("\n", -1)) {
            boolean joins = !before.trim().isEmpty() && !line.trim().isEmpty() && !line.startsWith(" ")
                    && !line.startsWith("\t") && !line.startsWith("==") && !before.startsWith("==");
            if (joins) out.append(' ').append(line.trim());
            else out.append(out.length() > 0 ? "\n" : "").append(line.trim());
            before = line;
        }
        return out.toString();
    }

    // ---- what the rows do ----

    /** Read only when opened. No archive, saved history or share intent. */
    private void showCrashes() {
        Device device = Device.current(this);
        if (!device.ios() || crashes != null) return;
        AlertDialog dialog = Dialogs.builder(this).setTitle(R.string.crashes_title)
                .setMessage(R.string.crashes_reading).setPositiveButton(android.R.string.ok, null).show();
        crashes = dialog;
        dialog.setOnDismissListener(d -> crashes = null);
        new Thread(() -> {
            java.util.List<AppCrashes.Entry> entries;
            try {
                entries = AppCrashes.read(new java.io.File(device.home(this), "ikernel.log"));
            } catch (IOException | SecurityException | UnsupportedOperationException e) {
                entries = null;
            }
            final java.util.List<AppCrashes.Entry> found = entries;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                if (device != Device.current(this)) { dialog.dismiss(); return; }
                if (found == null) { dialog.setMessage(getString(R.string.crashes_failed)); return; }
                StringBuilder message = new StringBuilder(getString(R.string.crashes_scope,
                        AppCrashes.GROUPS, AppCrashes.LIMIT / 1024));
                if (found.isEmpty()) message.append("\n\n").append(getString(R.string.crashes_empty));
                for (AppCrashes.Entry e : found) {
                    message.append("\n\n").append(getString(e.extension ? R.string.crashes_extension
                            : R.string.crashes_app, e.process, e.signal, e.count));
                }
                dialog.setMessage(message);
            });
        }, "app-crashes").start();
    }

    /** The logs in an archive (LogShare), made on a thread of its own, then the share sheet. */
    private void shareLogs() {
        if (collecting) return;
        collecting = true;
        if (logsDetail != null) {
            logsDetail.setText(R.string.logs_collecting);
            logsDetail.setTextColor(GREY);
        }
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            java.io.File zip = null;
            String error = null;
            try {
                zip = LogShare.collect(app);
            } catch (IOException | RuntimeException e) {
                error = String.valueOf(e.getMessage());
            }
            final java.io.File z = zip;
            final String err = error;
            runOnUiThread(() -> {
                collecting = false;
                if (isFinishing() || isDestroyed()) return;
                if (logsDetail != null) {
                    logsDetail.setText(z != null ? getString(R.string.settings_logs_detail) : getString(R.string.logs_failed, err));
                    logsDetail.setTextColor(z != null ? GREY : RED);
                }
                if (z != null) LogShare.share(this, z);
            });
        }, "logs").start();
    }

    /** This device and app, as a Markdown list: the logs' device.txt. */
    static String device(android.content.Context c) {
        StringBuilder s = new StringBuilder();
        s.append("- F18droid: ").append(AppInfo.currentVersion(c)).append('\n');
        s.append("- Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (").append(Build.DEVICE).append(")\n");
        if (Build.VERSION.SDK_INT >= 31) s.append("- SoC: ").append(Build.SOC_MANUFACTURER).append(' ').append(Build.SOC_MODEL).append('\n');
        else s.append("- Hardware: ").append(Build.HARDWARE).append('\n');
        s.append("- Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        s.append("- ROM: ").append(Build.DISPLAY).append('\n');
        s.append("- Kernel: ").append(Setup.kernelRelease()).append('\n');
        s.append("- Memory: ").append(Setup.bytes(Setup.totalMemory(c))).append('\n');
        Setup.CpuCheck cpu = Setup.checkCpu();
        String missing = cpu.missingRequired;
        s.append("- CPU: ").append(missing == null ? "ok" : missing.isEmpty() ? "not arm64" : "missing " + missing)
                .append(cpu.emulated == null ? "" : ", in software: " + cpu.emulated).append('\n');
        s.append("- Setup: ").append(Setup.needed(c) ? "not done" : "done")
                .append(", firmware ").append(Kernel.hasFirmware(c) ? "installed" : "not installed").append('\n');
        return s.toString();
    }

    private String version() {
        return AppInfo.displayVersion(this);
    }

    // ---- the pieces ----

    private int dp(float v) {
        return ui.dp(v);
    }

    private TextView label(LinearLayout parent, CharSequence s, float sp, int color) {
        return ui.label(parent, s, sp, color);
    }

    private void paragraph(CharSequence s) {
        ui.paragraph(body, s);
    }

    /** A card of rows, with a heading above it if one is given. */
    private LinearLayout group(String heading) {
        return ui.card(body, heading);
    }

    /** A row of a card: its label, a line under it if given (returned, to change), and a chevron. */
    private TextView row(LinearLayout group, String label, String detail, View.OnClickListener click) {
        return ui.row(group, label, detail, click);
    }

    private TextView row(LinearLayout group, String label, String detail, int help, View.OnClickListener click) {
        return ui.row(group, label, detail, help, click);
    }

    private boolean hasAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (IOException e) {
            return getString(R.string.licenses_missing, name);
        }
    }
}
