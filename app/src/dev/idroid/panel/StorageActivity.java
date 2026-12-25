// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * R117.8-S1 Settings &gt; Storage: read-only physical/logical accounting, sparse detection,
 * complete-SHA-256 duplicate groups, hard-link de-duplication, and the existing safe Log
 * management entry. This activity never deletes files.
 */
public final class StorageActivity extends Activity {
    private static final int REQUEST_LOGS = 41;

    private Ui ui;
    private LinearLayout body;
    private TextView title;
    private TextView progressLine;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile StorageManager.Report report;
    private volatile boolean busy = true;
    private volatile int scanGeneration = 0;
    private volatile long lastProgressPost = 0L;
    private String fingerprint;

    @Override protected void onCreate(Bundle saved) {
        Ui.applyTheme(this);
        super.onCreate(saved);
        ui = new Ui(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        root.setFitsSystemWindows(true);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.dp(8), ui.dp(12), ui.dp(16), ui.dp(4));
        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(34);
        back.setTextColor(ui.ok);
        back.setPadding(ui.dp(8), 0, ui.dp(12), ui.dp(4));
        back.setContentDescription(getString(R.string.back));
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        title = new TextView(this);
        title.setText(R.string.storage_title);
        title.setTextSize(28);
        title.setTextColor(ui.textPrimary);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(title);
        root.addView(bar);
        ScrollView scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(24));
        scroll.addView(body);
        ui.column(body);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        fingerprint = StorageManager.fingerprint(this);
        StorageManager.Report cached = StorageManager.CACHE.get(fingerprint, System.currentTimeMillis());
        if (cached != null) {
            report = cached;
            busy = false;
            render();
        } else {
            startScan();
        }
    }

    @Override protected void onDestroy() {
        scanGeneration++;
        super.onDestroy();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_LOGS) {
            // Log management may have deleted logs; never show a stale cached result after it.
            StorageManager.CACHE.invalidate();
            startScan();
        }
    }

    private void startScan() {
        final int gen = ++scanGeneration;
        final String startFp = StorageManager.fingerprint(this);
        fingerprint = startFp;
        busy = true;
        report = null;
        render();
        final StorageManager.Cancellation cancel = new StorageManager.Cancellation() {
            @Override public boolean isCancelled() {
                return gen != scanGeneration || isFinishing() || isDestroyed();
            }
        };
        final StorageManager.ProgressListener listener = new StorageManager.ProgressListener() {
            @Override public void onProgress(final StorageManager.Progress p) {
                long now = System.currentTimeMillis();
                if (now - lastProgressPost < 250L) return;
                lastProgressPost = now;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (gen != scanGeneration || isFinishing() || isDestroyed() || progressLine == null) return;
                        progressLine.setText(getString(R.string.storage_scanning_progress,
                                p.visited, StorageManager.bytes(p.physicalBytes)));
                    }
                });
            }
        };
        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                final StorageManager.Report r = StorageManager.scan(app, cancel, listener);
                main.post(new Runnable() {
                    @Override public void run() {
                        if (gen != scanGeneration || isFinishing() || isDestroyed()) return;
                        report = r;
                        busy = false;
                        // Recompute at completion: stable changes during the scan must not be
                        // cached; ignored Guest runtime noise does not change this fingerprint.
                        String endFp = StorageManager.fingerprint(app);
                        fingerprint = endFp;
                        StorageManager.cacheCompletedScan(startFp, endFp, r);
                        render();
                    }
                });
            }
        }, "storage-scan").start();
    }

    private void render() {
        if (isFinishing() || isDestroyed()) return;
        body.removeAllViews();
        progressLine = null;
        ui.paragraph(body, getString(R.string.storage_intro));
        if (busy) {
            LinearLayout scanning = ui.card(body, getString(R.string.storage_actual_title));
            progressLine = ui.text(scanning, getString(R.string.storage_scanning), 15,
                    ui.textSecondary, ui.dp(20));
            return;
        }
        final StorageManager.Report r = report;
        if (r == null) return;

        // 1. Top: F18 actual physical usage, sample time, Android data availability.
        LinearLayout top = ui.card(body, getString(R.string.storage_actual_title));
        ui.row(top, getString(R.string.storage_actual_physical),
                StorageManager.bytes(r.physicalBytes) + " · "
                        + getString(R.string.storage_files_count, r.fileCount), null);
        ui.row(top, getString(R.string.storage_sampled_at), formatTime(r.sampleTimeMillis), null);
        if (r.availability != null && r.availability.known) {
            ui.row(top, getString(R.string.storage_data_available),
                    StorageManager.bytes(r.availability.availableBytes) + " / "
                            + StorageManager.bytes(r.availability.totalBytes), null);
        } else {
            ui.row(top, getString(R.string.storage_data_available),
                    getString(R.string.storage_data_unavailable), null);
        }
        if (r.unknownCount > 0) {
            String sample = r.unknownPaths.isEmpty() ? "" : " · " + r.unknownPaths.get(0);
            ui.row(top, getString(R.string.storage_unknown),
                    getString(R.string.storage_unknown_warning, r.unknownCount) + sample, null);
        }
        ui.footer(top, r.cancelled || !r.complete
                ? getString(R.string.storage_scan_partial)
                : getString(R.string.storage_scan_complete));

        // 2. Logical vs physical.
        LinearLayout logical = ui.card(body, getString(R.string.storage_logical_title));
        ui.row(logical, getString(R.string.storage_logical_size),
                StorageManager.bytes(r.logicalBytes), null);
        ui.row(logical, getString(R.string.storage_physical_size),
                StorageManager.bytes(r.physicalBytes), null);
        ui.row(logical, getString(R.string.storage_sparse_size),
                StorageManager.bytes(r.sparseBytes), null);
        ui.footer(logical, getString(R.string.storage_sparse_note));

        // 3. Guest data.
        LinearLayout guest = ui.card(body, getString(R.string.storage_guest_title));
        ui.row(guest, getString(R.string.storage_guest_root),
                getString(R.string.storage_physical_logical,
                        StorageManager.bytes(r.guestRootPhysical),
                        StorageManager.bytes(r.guestRootLogical)), null);
        if (r.diskImages.isEmpty()) {
            ui.row(guest, getString(R.string.storage_guest_disk),
                    getString(R.string.storage_physical_logical,
                            StorageManager.bytes(r.guestDiskPhysical),
                            StorageManager.bytes(r.guestDiskLogical)), null);
        } else {
            int shown = 0;
            for (StorageManager.Item img : r.diskImages) {
                if (shown++ >= 5) break;
                ui.row(guest, img.path,
                        getString(R.string.storage_disk_detail,
                                StorageManager.bytes(img.physicalBytes),
                                StorageManager.bytes(img.logicalBytes),
                                StorageManager.bytes(img.sparseBytes)), null);
            }
        }
        ui.row(guest, getString(R.string.storage_guest_media),
                getString(R.string.storage_physical_logical,
                        StorageManager.bytes(r.guestMediaPhysical),
                        StorageManager.bytes(r.guestMediaLogical)), null);
        ui.row(guest, getString(R.string.storage_guest_log),
                getString(R.string.storage_physical_logical,
                        StorageManager.bytes(r.guestLogPhysical),
                        StorageManager.bytes(r.guestLogLogical)), null);

        // 4. Other space.
        LinearLayout other = ui.card(body, getString(R.string.storage_other_title));
        ui.row(other, getString(R.string.storage_host_log),
                getString(R.string.storage_physical_logical,
                        StorageManager.bytes(r.hostLogPhysical),
                        StorageManager.bytes(r.hostLogLogical)), null);
        ui.row(other, getString(R.string.storage_temp_cache),
                getString(R.string.storage_physical_logical,
                        StorageManager.bytes(r.cachePhysical),
                        StorageManager.bytes(r.cacheLogical)), null);
        ui.row(other, getString(R.string.storage_camera_resources),
                getString(R.string.storage_physical_logical,
                        StorageManager.bytes(r.cameraResourcePhysical),
                        StorageManager.bytes(r.cameraResourceLogical)), null);
        ui.row(other, getString(R.string.storage_other_runtime),
                getString(R.string.storage_physical_logical,
                        StorageManager.bytes(r.otherPhysical),
                        StorageManager.bytes(r.otherLogical)), null);

        // 5. Duplicate files.
        LinearLayout dup = ui.card(body, getString(R.string.storage_dup_title));
        ui.row(dup, getString(R.string.storage_theoretical_reclaimable),
                StorageManager.bytes(r.theoreticalReclaimable), null);
        ui.row(dup, getString(R.string.storage_safe_reclaimable),
                StorageManager.bytes(r.safeReclaimable), null);
        ui.row(dup, getString(R.string.storage_approval_reclaimable),
                StorageManager.bytes(r.ownerApprovalReclaimable), null);
        ui.row(dup, getString(R.string.storage_protected_dup),
                getString(R.string.storage_protected_dup_detail, r.protectedDuplicateCopies,
                        StorageManager.bytes(r.protectedDuplicateBytes)), null);

        if (r.duplicates.isEmpty()) {
            ui.footer(dup, getString(R.string.storage_no_dup));
        } else {
            int n = 0;
            for (StorageManager.DuplicateGroup g : r.duplicates) {
                if (n++ >= 10) break;
                long physical = 0L;
                for (StorageManager.Item c : g.copies) if (c.physicalBytes > 0) physical += c.physicalBytes;
                String extra = g.protectedCopies > 0
                        ? " · " + getString(R.string.storage_protected) + " " + g.protectedCopies : "";
                ui.row(dup, g.copies.get(0).path,
                        getString(R.string.storage_full_sha_group, g.copies.size(),
                                StorageManager.bytes(g.theoreticalReclaimable))
                                + " · " + StorageManager.bytes(g.logicalSize)
                                + " / " + StorageManager.bytes(physical) + extra, null);
            }
        }
        if (r.hardLinks.isEmpty()) {
            ui.footer(dup, getString(R.string.storage_no_hardlink));
        } else {
            int n = 0;
            for (StorageManager.HardLinkGroup g : r.hardLinks) {
                if (n++ >= 8) break;
                ui.row(dup, g.links.get(0).path,
                        getString(R.string.storage_hardlink_group, g.links.size())
                                + " · " + StorageManager.bytes(g.physicalBytes), null);
            }
        }
        if (r.unverifiedCandidates.isEmpty()) {
            ui.footer(dup, getString(R.string.storage_no_unverified));
        } else {
            int n = 0;
            for (StorageManager.SimilarGroup s : r.unverifiedCandidates) {
                if (n++ >= 8) break;
                ui.row(dup, s.files.get(0).path,
                        getString(R.string.storage_unverified_group, s.files.size(),
                                StorageManager.bytes(s.size))
                                + " · " + s.reason, null);
            }
        }
        if (r.smallSameSizeFiles > 0) {
            ui.footer(dup, getString(R.string.storage_small_unverified,
                    r.smallSameSizeFiles, StorageManager.bytes(r.smallSameSizeBytes)));
        }
        if (r.sparseSkippedDuplicates > 0) {
            ui.footer(dup, getString(R.string.storage_sparse_skipped, r.sparseSkippedDuplicates));
        }
        for (String p : r.protectedPaths) ui.footer(dup, "• " + p);
        ui.footer(dup, r.note);

        // 6. Cleanup entry: only the existing safe Log management page, plus read-only refresh.
        LinearLayout actions = ui.card(body, getString(R.string.storage_actions));
        ui.row(actions, getString(R.string.log_center_title), getString(R.string.storage_open_logs_detail),
                v -> startActivityForResult(new Intent(this, LogCenterActivity.class), REQUEST_LOGS));
        ui.row(actions, getString(R.string.storage_refresh), getString(R.string.storage_refresh_detail),
                v -> {
                    StorageManager.CACHE.invalidate();
                    startScan();
                });
        ui.paragraph(body, getString(R.string.storage_note));
    }

    private static String formatTime(long millis) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(millis));
    }
}