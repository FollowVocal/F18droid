// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** R117.8 Settings > Log management: browse categories, preview space, selectively clean. */
public final class LogCenterActivity extends Activity {
    private Ui ui;
    private LinearLayout body;
    private ScrollView scroll;
    private TextView title;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile List<LogCenter.Entry> entries = new ArrayList<LogCenter.Entry>();
    private LogCenter.Category filter;
    private boolean busy;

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
        title.setText(R.string.log_center_title);
        title.setTextSize(28);
        title.setTextColor(ui.textPrimary);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(title);
        root.addView(bar);
        scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(24));
        scroll.addView(body);
        ui.column(body);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        scan();
    }

    private void scan() {
        busy = true;
        render();
        new Thread(() -> {
            final List<LogCenter.Entry> list = LogCenter.inventory(this);
            main.post(() -> { entries = list; busy = false; render(); });
        }, "log-scan").start();
    }

    private void render() {
        if (isFinishing() || isDestroyed()) return;
        body.removeAllViews();
        ui.paragraph(body, getString(R.string.log_center_intro));
        if (busy) { ui.text(body, getString(R.string.log_scanning), 15, ui.textSecondary, ui.dp(20)); return; }
        Map<LogCenter.Category, Long> sums = LogCenter.categoryBytes(entries);
        LinearLayout overview = ui.card(body, getString(R.string.log_overview));
        long total = LogCenter.totalBytes(entries);
        ui.row(overview, getString(R.string.log_total), StorageManager.bytes(total), null);
        ui.row(overview, getString(R.string.log_live), StorageManager.bytes(sums.get(LogCenter.Category.LIVE)), null);
        ui.row(overview, getString(R.string.log_history), StorageManager.bytes(sums.get(LogCenter.Category.HISTORY)), null);
        ui.row(overview, getString(R.string.log_diagnostic), StorageManager.bytes(sums.get(LogCenter.Category.DIAGNOSTIC)), null);
        ui.row(overview, getString(R.string.log_temp), StorageManager.bytes(sums.get(LogCenter.Category.TEMP)), null);
        ui.row(overview, getString(R.string.log_protected), StorageManager.bytes(sums.get(LogCenter.Category.PROTECTED)), null);
        long newest = 0;
        for (LogCenter.Entry e : entries) newest = Math.max(newest, e.mtime);
        ui.row(overview, getString(R.string.log_last_updated),
                newest == 0 ? getString(R.string.log_none) : new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date(newest)), null);
        ui.footer(overview, getString(R.string.log_protected_note));

        LinearLayout filterCard = ui.card(body, getString(R.string.log_filter));
        ui.row(filterCard, getString(R.string.log_all), getString(R.string.log_filter_hint), v -> { filter = null; render(); });
        addFilter(filterCard, R.string.log_live, LogCenter.Category.LIVE);
        addFilter(filterCard, R.string.log_history, LogCenter.Category.HISTORY);
        addFilter(filterCard, R.string.log_diagnostic, LogCenter.Category.DIAGNOSTIC);
        addFilter(filterCard, R.string.log_temp, LogCenter.Category.TEMP);
        addFilter(filterCard, R.string.log_protected, LogCenter.Category.PROTECTED);

        LinearLayout actions = ui.card(body, getString(R.string.log_actions));
        ui.row(actions, getString(R.string.log_preview_cleanup), getString(R.string.log_preview_detail),
                v -> previewCleanup(null));
        ui.row(actions, getString(R.string.log_apply_policy), getString(R.string.log_policy_detail),
                v -> applyPolicy());
        ui.row(actions, getString(R.string.log_cleanup_history), getString(R.string.log_cleanup_history_detail),
                v -> showAudit());
        ui.row(actions, getString(R.string.log_policy), getString(R.string.log_policy_summary,
                LogCenter.retentionDays(this), LogCenter.diagRetentionDays(this), LogCenter.maxFileMb(this),
                LogCenter.maxHistory(this), LogCenter.maxTotalMb(this)), v -> editPolicy());

        LinearLayout list = ui.card(body, getString(R.string.log_files));
        int shown = 0;
        for (LogCenter.Entry e : entries) {
            if (filter != null && e.category != filter) continue;
            if (shown++ >= 80) break;
            String cat = getString(categoryLabel(e.category));
            ui.row(list, e.rel, cat + " · " + StorageManager.bytes(e.size)
                    + (e.active ? " · " + getString(R.string.log_active) : "")
                    + " · " + new SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(new Date(e.mtime)),
                    v -> showFile(e));
        }
        if (shown == 0) ui.footer(list, getString(R.string.log_none));
    }

    private void addFilter(LinearLayout card, int label, LogCenter.Category c) {
        ui.row(card, getString(label), filter == c ? getString(R.string.log_selected) : "", v -> { filter = c; render(); });
    }

    private static int categoryLabel(LogCenter.Category c) {
        switch (c) {
            case LIVE: return R.string.log_live;
            case HISTORY: return R.string.log_history;
            case DIAGNOSTIC: return R.string.log_diagnostic;
            case TEMP: return R.string.log_temp;
            default: return R.string.log_protected;
        }
    }

    private void showFile(LogCenter.Entry e) {
        String msg = e.rel + "\n\n" + getString(categoryLabel(e.category)) + " · " + StorageManager.bytes(e.size)
                + "\n" + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(e.mtime))
                + "\n\n" + e.reason;
        Dialogs.builder(this).setTitle(e.file.getName()).setMessage(msg)
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void previewCleanup(LogCenter.Category only) {
        if (busy) return;
        List<LogCenter.Entry> candidates = LogCenter.preview(this, entries, only, false);
        if (candidates.isEmpty()) {
            Dialogs.builder(this).setTitle(R.string.log_preview_cleanup).setMessage(R.string.log_nothing)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        StringBuilder sb = new StringBuilder(getString(R.string.log_preview_message_1, candidates.size(),
                StorageManager.bytes(LogCenter.totalBytes(candidates))) + "\n\n");
        int n = 0;
        for (LogCenter.Entry e : candidates) {
            if (n++ >= 20) { sb.append("… ").append(candidates.size() - 20).append(" +\n"); break; }
            sb.append(e.rel).append("  (").append(StorageManager.bytes(e.size)).append(")\n");
        }
        Dialogs.danger(Dialogs.builder(this).setTitle(R.string.log_confirm_title).setMessage(sb.toString())
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.log_confirm_button, (d, w) -> runCleanup(candidates)).show());
    }

    private void runCleanup(List<LogCenter.Entry> candidates) {
        busy = true;
        render();
        new Thread(() -> {
            final LogCenter.Result r = LogCenter.cleanup(this, candidates);
            main.post(() -> {
                busy = false;
                Dialogs.builder(this).setTitle(R.string.log_cleanup_done)
                        .setMessage(getString(R.string.log_cleanup_result, r.deleted, r.failed,
                                StorageManager.bytes(r.actualFreed)))
                        .setPositiveButton(android.R.string.ok, null).show();
                scan();
            });
        }, "log-cleanup").start();
    }

    private void editPolicy() {
        String[] labels = {
                getString(R.string.log_retention_days, LogCenter.retentionDays(this)),
                getString(R.string.log_diag_days, LogCenter.diagRetentionDays(this)),
                getString(R.string.log_max_file, LogCenter.maxFileMb(this)),
                getString(R.string.log_max_history, LogCenter.maxHistory(this)),
                getString(R.string.log_max_total, LogCenter.maxTotalMb(this))
        };
        ui.choose(getString(R.string.log_policy), labels, -1, which -> {
            int[] vals = {7, 14, 16, 10, 200};
            final int idx = which;
            android.widget.EditText input = new android.widget.EditText(this);
            input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            input.setText(String.valueOf(vals[idx]));
            Dialogs.builder(this).setTitle(labels[idx]).setView(input)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok, (d, w) -> {
                        int v = 1;
                        try { v = Math.max(1, Integer.parseInt(input.getText().toString().trim())); } catch (Exception ignored) {}
                        LogCenter.setPolicy(this,
                                idx == 0 ? v : LogCenter.retentionDays(this),
                                idx == 1 ? v : LogCenter.diagRetentionDays(this),
                                idx == 2 ? v : LogCenter.maxFileMb(this),
                                idx == 3 ? v : LogCenter.maxHistory(this),
                                idx == 4 ? v : LogCenter.maxTotalMb(this));
                        render();
                    }).show();
        });
    }

    private void applyPolicy() {
        if (busy) return;
        Dialogs.danger(Dialogs.builder(this).setTitle(R.string.log_apply_policy)
                .setMessage(R.string.log_apply_policy_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    busy = true; render();
                    new Thread(() -> {
                        final LogCenter.Result r = LogCenter.enforcePolicy(this);
                        main.post(() -> {
                            busy = false;
                            Dialogs.builder(this).setTitle(R.string.log_cleanup_done)
                                    .setMessage(getString(R.string.log_cleanup_result, r.deleted, r.failed,
                                            StorageManager.bytes(r.actualFreed)))
                                    .setPositiveButton(android.R.string.ok, null).show();
                            scan();
                        });
                    }, "log-policy").start();
                }).show());
    }

    private void showAudit() {
        String h = LogCenter.auditHistory(this);
        Dialogs.builder(this).setTitle(R.string.log_cleanup_history)
                .setMessage(h == null || h.isEmpty() ? getString(R.string.log_no_history) : h)
                .setPositiveButton(android.R.string.ok, null).show();
    }
}
