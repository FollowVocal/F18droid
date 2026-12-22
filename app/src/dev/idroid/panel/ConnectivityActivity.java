// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedDispatcher;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.List;

/**
 * R117.1.1/R117.1.2.1 unified, user-initiated connectivity permission UI.
 * Basic Wi-Fi state uses no location permission. Optional nearby Wi-Fi scanning
 * requests ACCESS_FINE_LOCATION only after the user taps Scan, explains Android's
 * startScan()/getScanResults() requirement, and never asks automatically at startup.
 * The page itself never blocks Guest startup: nothing is requested until the user
 * taps a row/button.
 */
public final class ConnectivityActivity extends Activity {
    private static final String PREFS = "connectivity_permissions";
    private static final int REQ_WIFI = 201;
    private static final int REQ_BT_SCAN = 202;
    private static final int REQ_BT_CONNECT = 203;
    private static final int REQ_PHONE = 204;

    private Ui ui;
    private int WHITE, GREY, GREEN, RED;
    private TextView back, title;
    private LinearLayout body;
    private ScrollView scroll;
    private boolean pendingScan;
    private boolean pendingCellularRefresh;
    private boolean pendingBluetoothRefresh;
    private String scanMessage = "";
    private final Handler scanUi = new Handler(Looper.getMainLooper());
    private final Runnable scanUiRefresh = () -> {
        if (isFinishing() || isDestroyed()) return;
        String status = WifiLink.lastScanStatus();
        if ("system_throttled".equals(status)) {
            scanMessage = getString(R.string.connectivity_wifi_scan_system_throttled);
        } else if ("throttled".equals(status)) {
            scanMessage = getString(R.string.connectivity_wifi_scan_throttled);
        } else if ("waiting_quota".equals(status)) {
            scanMessage = getString(R.string.connectivity_wifi_scan_waiting_quota);
        } else if ("retry_exhausted".equals(status)) {
            scanMessage = getString(R.string.connectivity_wifi_scan_retry_exhausted);
        } else if ("reused_cache".equals(status)) {
            int age = WifiLink.cachedResultAgeSeconds();
            scanMessage = age >= 0
                    ? getString(R.string.connectivity_wifi_scan_reused_cache, age)
                    : getString(R.string.connectivity_wifi_scan_reused_cache_unknown);
        } else if ("stale".equals(status)) {
            scanMessage = getString(R.string.connectivity_wifi_scan_stale);
        } else if ("permission".equals(status)) {
            scanMessage = getString(R.string.connectivity_wifi_scan_need_permission);
        } else if ("timeout".equals(status)) {
            scanMessage = getString(R.string.connectivity_wifi_scan_failed_reason,
                    getString(R.string.connectivity_wifi_scan_failure_timeout));
        } else if ("unavailable".equals(status)) {
            scanMessage = getString(R.string.connectivity_wifi_scan_failed_reason,
                    failureReasonLabel());
        } else if ("updated".equals(status) || "empty".equals(status)
                || "awaiting".equals(status)) {
            scanMessage = "";
        }
        render();
    };

    @Override protected void onCreate(Bundle saved) {
        Ui.applyTheme(this);
        Ui.applyIcon(this);
        super.onCreate(saved);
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
        back.setOnClickListener(v -> finish());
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
        if (Build.VERSION.SDK_INT >= 33) takeBack();
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        WifiLink.setForegroundVisible(true);
        // Permission may have been granted or revoked in system Settings.
        CellularLink.permissionChanged(this);
        if (Build.VERSION.SDK_INT >= 31) BluetoothHostBridge.permissionChanged(this);
        WifiLink.permissionChanged(this);
        render();
    }

    @Override protected void onStop() {
        // Release the foreground scan reservation; never leave a permanent guard after
        // the Connectivity page leaves the foreground.
        WifiLink.setForegroundVisible(false);
        BluetoothHostBridge.stopScan();
        super.onStop();
    }

    @Override protected void onDestroy() {
        scanUi.removeCallbacks(scanUiRefresh);
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("scan_message", scanMessage);
    }

    @android.annotation.TargetApi(33)
    private void takeBack() {
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::finish);
    }

    @Override @SuppressWarnings("deprecation")
    public void onBackPressed() {
        finish();
    }

    private void render() {
        if (isFinishing() || isDestroyed()) return;
        body.removeAllViews();
        title.setText(R.string.connectivity_title);
        ui.paragraph(body, getString(R.string.connectivity_intro));

        LinearLayout perms = ui.card(body, getString(R.string.connectivity_permissions_heading));
        permissionRow(perms, ConnectivityPermissionPolicy.WIFI_NEARBY,
                R.string.permission_wifi_title, R.string.permission_wifi_detail,
                R.string.permission_wifi_rationale, REQ_WIFI, null);
        wifiScanLocationRow(perms);
        permissionRow(perms, ConnectivityPermissionPolicy.BLUETOOTH_SCAN,
                R.string.permission_bt_scan_title, R.string.permission_bt_scan_detail,
                R.string.permission_bt_scan_rationale, REQ_BT_SCAN, null);
        permissionRow(perms, ConnectivityPermissionPolicy.BLUETOOTH_CONNECT,
                R.string.permission_bt_connect_title, R.string.permission_bt_connect_detail,
                R.string.permission_bt_connect_rationale, REQ_BT_CONNECT, null);
        permissionRow(perms, ConnectivityPermissionPolicy.PHONE_STATE,
                R.string.permission_phone_title, R.string.permission_phone_detail,
                R.string.permission_phone_rationale, REQ_PHONE, null);

        LinearLayout wifi = ui.card(body, getString(R.string.connectivity_wifi_heading));
        ui.row(wifi, getString(R.string.connectivity_wifi_scan),
                getString(R.string.connectivity_wifi_scan_detail), v -> userScan());
        if (!scanMessage.isEmpty())
            ui.paragraph(body, scanMessage);
        ui.row(wifi, getString(R.string.connectivity_wifi_scan_status_title),
                scanStatusDetails(), v -> { render(); });
        ui.row(wifi, getString(R.string.connectivity_wifi_state),
                wifiStateSummary(), v -> { render(); });
        ui.row(wifi, getString(R.string.connectivity_wifi_results_title),
                scanResultsSummary(), v -> { render(); });
        ui.footer(wifi, getString(R.string.connectivity_wifi_privacy_note));

        LinearLayout cellular = ui.card(body, getString(R.string.connectivity_cellular_heading));
        ui.row(cellular, getString(R.string.connectivity_cellular_state),
                cellularSummary(), v -> {
                    CellularLink.refresh();
                    render();
                });
        ui.footer(cellular, getString(R.string.connectivity_cellular_note));

        LinearLayout bt = ui.card(body, getString(R.string.connectivity_bluetooth_heading));
        ui.row(bt, getString(R.string.connectivity_bluetooth_state),
                bluetoothSummary(), v -> { if (BluetoothHostBridge.permitted(this)) render(); });
        ui.row(bt, getString(R.string.connectivity_bluetooth_paired),
                pairedSummary(), v -> { if (BluetoothHostBridge.permitted(this)) render(); });
        ui.footer(bt, getString(R.string.connectivity_bluetooth_note));
    }

    private void permissionRow(LinearLayout group, String feature, int titleRes, int detailRes,
                               int rationaleRes, int requestCode, Runnable afterGrant) {
        boolean granted = isGranted(feature);
        String permission = ConnectivityPermissionPolicy.permissionFor(feature, Build.VERSION.SDK_INT);
        boolean notRequired = permission == null
                && ConnectivityPermissionPolicy.WIFI_NEARBY.equals(feature);
        String state;
        if (notRequired) state = getString(R.string.permission_not_required);
        else if (permission == null) state = getString(R.string.permission_unsupported);
        else if (granted) state = getString(R.string.permission_granted);
        else state = getString(R.string.permission_not_granted);
        ui.row(group, getString(titleRes), getString(detailRes) + " · " + state, v -> {
            if (permission == null) {
                toast(getString(notRequired ? R.string.permission_not_required
                        : R.string.permission_unsupported));
                return;
            }
            ask(feature, requestCode, rationaleRes, afterGrant);
        });
    }

    private void wifiScanLocationRow(LinearLayout group) {
        String permission = ConnectivityPermissionPolicy.ACCESS_FINE_LOCATION;
        boolean granted = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
        boolean locationOn = WifiLink.locationServicesEnabled(this);
        String state;
        if (!granted) state = getString(R.string.permission_not_granted);
        else if (!locationOn) state = getString(R.string.permission_wifi_scan_service_off);
        else state = getString(R.string.permission_granted);
        ui.row(group, getString(R.string.permission_wifi_scan_title),
                getString(R.string.permission_wifi_scan_detail) + " · " + state, v -> {
                    if (!granted) {
                        ask(ConnectivityPermissionPolicy.WIFI_SCAN_LOCATION, REQ_WIFI,
                                R.string.permission_wifi_scan_rationale, null);
                    } else if (!locationOn) {
                        showLocationOffDialog();
                    } else {
                        render();
                    }
                });
    }

    private boolean isGranted(String feature) {
        String permission = ConnectivityPermissionPolicy.permissionFor(feature, Build.VERSION.SDK_INT);
        return permission != null
                && checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean wasRequested(String feature) {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("requested_" + feature, false);
    }

    private void markRequested(String feature) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean("requested_" + feature, true).apply();
    }

    private static String scanPrefKey(String permission) {
        if (WifiScanPolicy.NEARBY_WIFI_DEVICES.equals(permission))
            return ConnectivityPermissionPolicy.WIFI_NEARBY;
        return ConnectivityPermissionPolicy.WIFI_SCAN_LOCATION;
    }

    private void ask(String feature, int requestCode, int rationaleRes, Runnable afterGrant) {
        String permission = ConnectivityPermissionPolicy.permissionFor(feature, Build.VERSION.SDK_INT);
        if (permission == null) {
            toast(getString(R.string.permission_unsupported));
            return;
        }
        boolean granted = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
        boolean canShow = shouldShowRequestPermissionRationale(permission);
        int decision = ConnectivityPermissionPolicy.decide(feature, Build.VERSION.SDK_INT,
                granted, wasRequested(feature), canShow);
        if (decision == ConnectivityPermissionPolicy.GRANTED) {
            if (afterGrant != null) afterGrant.run();
            render();
            return;
        }
        if (decision == ConnectivityPermissionPolicy.UNSUPPORTED) {
            toast(getString(R.string.permission_unsupported));
            return;
        }
        if (decision == ConnectivityPermissionPolicy.OPEN_SETTINGS) {
            Dialogs.builder(this)
                    .setTitle(R.string.permission_open_settings_title)
                    .setMessage(R.string.permission_open_settings_detail)
                    .setPositiveButton(R.string.permission_open_settings, (d, w) -> openAppSettings())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        // Explain the exact purpose first. Nothing is requested until the user taps Allow.
        Dialogs.builder(this)
                .setTitle(getString(R.string.permission_rationale_title))
                .setMessage(getString(rationaleRes))
                .setPositiveButton(R.string.permission_allow, (d, w) -> {
                    markRequested(feature);
                    requestPermissions(new String[] { permission }, requestCode);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void userScan() {
        int state = WifiLink.scanState(this);
        if (state == WifiScanPolicy.UNSUPPORTED) {
            reportScan(WifiLink.SCAN_UNSUPPORTED);
            return;
        }
        if (state == WifiScanPolicy.CHANGE_WIFI_STATE_MISSING) {
            reportScan(WifiLink.SCAN_CONFIG_ERROR);
            return;
        }
        if (state == WifiScanPolicy.WIFI_SERVICE_UNAVAILABLE) {
            reportScan(WifiLink.SCAN_UNAVAILABLE);
            return;
        }
        if (state == WifiScanPolicy.LOCATION_SERVICES_OFF) {
            reportScan(WifiLink.SCAN_LOCATION_OFF);
            showLocationOffDialog();
            return;
        }
        if (state != WifiScanPolicy.READY) {
            pendingScan = true;
            askScanPermissions();
            return;
        }
        runScan();
    }

    /**
     * R117.1.2.1: requests only the missing scan permissions (Nearby on API 33+, and
     * ACCESS_FINE_LOCATION for startScan()/getScanResults()) after an explicit tap.
     * Never loops: a previously denied permission that Android will not show again
     * routes to app settings.
     */
    private void askScanPermissions() {
        boolean nearby = checkSelfPermission(WifiScanPolicy.NEARBY_WIFI_DEVICES)
                == PackageManager.PERMISSION_GRANTED;
        boolean fine = checkSelfPermission(WifiScanPolicy.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        String[] missing = WifiScanPolicy.missingPermissions(Build.VERSION.SDK_INT, nearby, fine);
        if (missing.length == 0) {
            pendingScan = false;
            runScan();
            return;
        }
        boolean needsSettings = false;
        for (String permission : missing) {
            if (wasRequested(scanPrefKey(permission))
                    && !shouldShowRequestPermissionRationale(permission)) {
                needsSettings = true;
            }
        }
        if (needsSettings) {
            pendingScan = false;
            Dialogs.builder(this)
                    .setTitle(R.string.permission_open_settings_title)
                    .setMessage(R.string.permission_wifi_scan_open_settings_detail)
                    .setPositiveButton(R.string.permission_open_settings, (d, w) -> openAppSettings())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        Dialogs.builder(this)
                .setTitle(R.string.permission_rationale_title)
                .setMessage(R.string.permission_wifi_scan_rationale)
                .setPositiveButton(R.string.permission_allow, (d, w) -> {
                    for (String permission : missing) markRequested(scanPrefKey(permission));
                    requestPermissions(missing, REQ_WIFI);
                })
                .setNegativeButton(android.R.string.cancel, (d, w) -> {
                    pendingScan = false;
                    scanMessage = getString(R.string.connectivity_wifi_scan_need_permission);
                    render();
                })
                .setOnCancelListener(d -> pendingScan = false)
                .show();
    }

    private void runScan() {
        reportScan(WifiLink.requestScan(this));
    }

    private void reportBlockedScan() {
        int state = WifiLink.scanState(this);
        if (state == WifiScanPolicy.CHANGE_WIFI_STATE_MISSING)
            reportScan(WifiLink.SCAN_CONFIG_ERROR);
        else if (state == WifiScanPolicy.WIFI_SERVICE_UNAVAILABLE)
            reportScan(WifiLink.SCAN_UNAVAILABLE);
        else if (state == WifiScanPolicy.LOCATION_SERVICES_OFF) reportScan(WifiLink.SCAN_LOCATION_OFF);
        else if (state == WifiScanPolicy.UNSUPPORTED) reportScan(WifiLink.SCAN_UNSUPPORTED);
        else reportScan(WifiLink.SCAN_NEED_PERMISSION);
    }

    private void reportScan(int state) {
        if (state == WifiLink.SCAN_STARTED || state == WifiLink.SCAN_COALESCED) {
            scanMessage = state == WifiLink.SCAN_COALESCED
                    ? getString(R.string.connectivity_wifi_scan_coalesced)
                    : getString(R.string.connectivity_wifi_scan_started);
            // Refresh the page shortly after the user-started scan so real results
            // appear without any background scan or polling loop.
            scanUi.removeCallbacks(scanUiRefresh);
            scanUi.postDelayed(scanUiRefresh, 3500L);
            scanUi.postDelayed(scanUiRefresh, 7000L);
            scanUi.postDelayed(scanUiRefresh, 16000L);
        } else if (state == WifiLink.SCAN_REUSED_CACHE) {
            int age = WifiLink.cachedResultAgeSeconds();
            scanMessage = age >= 0
                    ? getString(R.string.connectivity_wifi_scan_reused_cache, age)
                    : getString(R.string.connectivity_wifi_scan_reused_cache_unknown);
            scanUi.removeCallbacks(scanUiRefresh);
            scanUi.postDelayed(scanUiRefresh, 1500L);
        } else if (state == WifiLink.SCAN_NEED_PERMISSION) {
            int scanState = WifiLink.scanState(this);
            if (scanState == WifiScanPolicy.NEARBY_WIFI_REQUIRED)
                scanMessage = getString(R.string.connectivity_wifi_scan_need_nearby);
            else if (scanState == WifiScanPolicy.FINE_LOCATION_REQUIRED)
                scanMessage = getString(R.string.connectivity_wifi_scan_need_fine);
            else
                scanMessage = getString(R.string.connectivity_wifi_scan_need_permission);
        } else if (state == WifiLink.SCAN_CONFIG_ERROR) {
            scanMessage = getString(R.string.connectivity_wifi_scan_change_wifi_missing);
        } else if (state == WifiLink.SCAN_LOCATION_OFF) {
            scanMessage = getString(R.string.connectivity_wifi_scan_location_off);
        } else if (state == WifiLink.SCAN_THROTTLED) {
            scanMessage = getString(R.string.connectivity_wifi_scan_throttled);
        } else if (state == WifiLink.SCAN_LOCAL_BUDGET_DEFERRED) {
            scanMessage = getString(R.string.connectivity_wifi_scan_waiting_quota);
        } else if (state == WifiLink.SCAN_RETRY_EXHAUSTED) {
            scanMessage = getString(R.string.connectivity_wifi_scan_retry_exhausted);
        } else if (state == WifiLink.SCAN_SYSTEM_THROTTLED) {
            scanMessage = getString(R.string.connectivity_wifi_scan_system_throttled);
        } else if (state == WifiLink.SCAN_UNSUPPORTED) {
            scanMessage = getString(R.string.connectivity_wifi_scan_unsupported);
        } else {
            scanMessage = getString(R.string.connectivity_wifi_scan_failed_reason,
                    failureReasonLabel());
        }
        toast(scanMessage);
        render();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PHONE) CellularLink.permissionChanged(this);
        if (requestCode == REQ_BT_SCAN || requestCode == REQ_BT_CONNECT) {
            if (Build.VERSION.SDK_INT >= 31) BluetoothHostBridge.permissionChanged(this);
        }
        if (requestCode == REQ_WIFI) {
            boolean wasPending = pendingScan;
            pendingScan = false;
            if (wasPending) {
                if (WifiLink.scanState(this) == WifiScanPolicy.READY) runScan();
                else reportBlockedScan();
            }
        }
        render();
    }

    private void showLocationOffDialog() {
        Dialogs.builder(this)
                .setTitle(R.string.connectivity_location_settings_title)
                .setMessage(R.string.connectivity_wifi_scan_location_off)
                .setPositiveButton(R.string.connectivity_location_settings_open,
                        (d, w) -> openLocationSettings())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void openLocationSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS));
        } catch (RuntimeException e) {
            toast(getString(R.string.permission_open_settings_failed));
        }
    }

    private void openAppSettings() {
        try {
            Intent intent = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (RuntimeException e) {
            toast(getString(R.string.permission_open_settings_failed));
        }
    }

    /**
     * Basic Wi-Fi state is independent of the optional scan location permission: a
     * declined location request keeps this summary and Guest networking intact.
     */
    private String wifiStateSummary() {
        WifiLink link = WifiLink.currentForStatus();
        return link == null ? getString(R.string.connectivity_status_unavailable) : link.statusSummary();
    }

    private String scanStatusDetails() {
        String status = WifiLink.lastScanStatus();
        String statusText;
        if ("awaiting".equals(status)) {
            statusText = getString(R.string.connectivity_wifi_scan_status_scanning);
        } else if ("waiting_quota".equals(status)) {
            statusText = getString(R.string.connectivity_wifi_scan_waiting_quota);
        } else if ("system_throttled".equals(status)) {
            statusText = getString(R.string.connectivity_wifi_scan_status_system_throttled);
        } else if ("throttled".equals(status) || "retry_exhausted".equals(status)) {
            statusText = getString(R.string.connectivity_wifi_scan_status_limited);
        } else if ("reused_cache".equals(status) || "stale".equals(status)) {
            statusText = getString(R.string.connectivity_wifi_scan_status_cached);
        } else if ("updated".equals(status) || "empty".equals(status)) {
            statusText = getString(R.string.connectivity_wifi_scan_status_complete);
        } else if ("permission".equals(status)) {
            statusText = getString(R.string.connectivity_wifi_scan_need_permission);
        } else if ("unavailable".equals(status) || "timeout".equals(status)) {
            statusText = getString(R.string.connectivity_wifi_scan_failed_reason,
                    failureReasonLabel());
        } else {
            statusText = getString(R.string.connectivity_wifi_scan_status_idle);
        }
        StringBuilder out = new StringBuilder(statusText);
        long updatedMs = WifiLink.lastScanUpdatedAtWallMs();
        String updated = updatedMs < 0L
                ? getString(R.string.connectivity_wifi_scan_never_updated)
                : getString(R.string.connectivity_wifi_scan_last_updated,
                        android.text.format.DateFormat.getTimeFormat(this).format(
                                new java.util.Date(updatedMs)));
        out.append(" · ").append(updated);
        int age = WifiLink.cachedResultAgeSeconds();
        if (age >= 0) {
            out.append(" · ").append(getString(R.string.connectivity_wifi_scan_cache_age, age));
        }
        out.append(" · ").append(getString(R.string.connectivity_wifi_scan_result_count,
                WifiLink.scanResultCount()));
        String failure = WifiLink.lastScanFailureReason();
        if (!"none".equals(failure) && !"unavailable".equals(status)
                && !"timeout".equals(status) && !"system_throttled".equals(failure)
                && !"local_budget_deferred".equals(failure)) {
            out.append(" · ").append(getString(R.string.connectivity_wifi_scan_failed_reason,
                    failureReasonLabel()));
        }
        return out.toString();
    }

    private String failureReasonLabel() {
        String reason = WifiLink.lastScanFailureReason();
        if ("system_throttled".equals(reason)) {
            return getString(R.string.connectivity_wifi_scan_status_system_throttled);
        } else if ("local_budget_deferred".equals(reason)) {
            return getString(R.string.connectivity_wifi_scan_waiting_quota);
        } else if ("retry_exhausted".equals(reason)) {
            return getString(R.string.connectivity_wifi_scan_retry_exhausted);
        } else if ("scan_timeout".equals(reason)) {
            return getString(R.string.connectivity_wifi_scan_failure_timeout);
        } else if ("security_exception".equals(reason) || "permission_revoked".equals(reason)) {
            return getString(R.string.connectivity_wifi_scan_need_permission);
        } else if ("user_cooldown".equals(reason)) {
            return getString(R.string.connectivity_wifi_scan_throttled);
        } else if ("cached_result".equals(reason)) {
            return getString(R.string.connectivity_wifi_scan_stale);
        } else if ("wifi_service_unavailable".equals(reason)) {
            return getString(R.string.connectivity_wifi_scan_unavailable);
        } else {
            return getString(R.string.connectivity_wifi_scan_failure_start_rejected);
        }
    }

    private String scanResultsSummary() {
        List<String> lines = WifiLink.scanResultLines();
        if (lines.isEmpty()) return getString(R.string.connectivity_wifi_results_empty);
        StringBuilder out = new StringBuilder();
        int limit = Math.min(lines.size(), 5);
        for (int i = 0; i < limit; i++) {
            if (i > 0) out.append('\n');
            out.append(lines.get(i));
        }
        if (lines.size() > limit) {
            out.append('\n').append(getString(R.string.connectivity_wifi_results_more,
                    lines.size() - limit));
        }
        return out.toString();
    }

    private String cellularSummary() {
        File file = new File(Kernel.home(this), "cellular-state");
        String text = readSmall(file);
        if (text == null) return getString(R.string.connectivity_status_unavailable);
        StringBuilder out = new StringBuilder();
        for (String line : text.split("\n")) {
            if (line.startsWith("permission=") || line.startsWith("sim=") || line.startsWith("service=")
                    || line.startsWith("operator=") || line.startsWith("rat=") || line.startsWith("internet=")) {
                if (out.length() > 0) out.append(" · ");
                out.append(line);
            }
        }
        return out.length() == 0 ? getString(R.string.connectivity_status_unavailable) : out.toString();
    }

    private String bluetoothSummary() {
        if (!BluetoothHostBridge.supported(this)) return getString(R.string.permission_unsupported);
        if (!BluetoothHostBridge.permitted(this)) return getString(R.string.connectivity_status_permission_required);
        String snap = BluetoothHostBridge.refreshSnapshot(this);
        String adapter = field(snap, "adapter");
        String bonded = field(snap, "bonded");
        return "adapter=" + adapter + " · bonded=" + bonded;
    }

    private String pairedSummary() {
        if (!BluetoothHostBridge.permitted(this)) return getString(R.string.connectivity_status_permission_required);
        List<BluetoothHostBridge.DeviceInfo> devices = BluetoothHostBridge.pairedDevices(this);
        if (devices.isEmpty()) return getString(R.string.connectivity_bluetooth_none_paired);
        StringBuilder out = new StringBuilder();
        for (BluetoothHostBridge.DeviceInfo d : devices) {
            if (out.length() > 0) out.append(", ");
            out.append(d.name.isEmpty() ? d.address : d.name);
        }
        return out.toString();
    }

    private static String field(String snapshot, String key) {
        if (snapshot == null) return "unavailable";
        for (String line : snapshot.split("\n"))
            if (line.startsWith(key + "=")) return line.substring(key.length() + 1);
        return "unavailable";
    }

    private static String readSmall(File file) {
        if (file == null || !file.isFile() || file.length() > 4096) return null;
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (IOException e) {
            return null;
        }
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    private int dp(float v) { return ui.dp(v); }
}