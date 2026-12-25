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

/** R117.8 Settings > Storage: read-only accounting plus the safe Log management entry. */
public final class StorageActivity extends Activity {
    private Ui ui;
    private LinearLayout body;
    private TextView title;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile StorageManager.Report report;
    private volatile boolean busy = true;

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
        render();
        new Thread(() -> {
            final StorageManager.Report r = StorageManager.scan(this, 80);
            main.post(() -> { report = r; busy = false; render(); });
        }, "storage-scan").start();
    }

    private void render() {
        if (isFinishing() || isDestroyed()) return;
        body.removeAllViews();
        ui.paragraph(body, getString(R.string.storage_intro));
        LinearLayout actions = ui.card(body, getString(R.string.storage_actions));
        ui.row(actions, getString(R.string.log_center_title), getString(R.string.storage_open_logs_detail),
                v -> startActivity(new Intent(this, LogCenterActivity.class)));
        if (busy) { ui.text(body, getString(R.string.storage_scanning), 15, ui.textSecondary, ui.dp(20)); return; }
        StorageManager.Report r = report;
        if (r == null) return;
        LinearLayout sum = ui.card(body, getString(R.string.storage_summary));
        ui.row(sum, getString(R.string.storage_summary), StorageManager.bytes(r.appDataBytes) + " · " + getString(R.string.storage_files_count, r.fileCount), null);
        ui.footer(sum, r.sampleLimit);

        LinearLayout roots = ui.card(body, getString(R.string.storage_roots));
        int n = 0;
        for (StorageManager.Item it : r.roots) {
            if (n++ >= 30) break;
            ui.row(roots, it.path, StorageManager.bytes(it.size), null);
        }
        LinearLayout big = ui.card(body, getString(R.string.storage_largest));
        n = 0;
        for (StorageManager.Item it : r.largest) {
            if (n++ >= 20) break;
            ui.row(big, it.path, StorageManager.bytes(it.size), null);
        }
        LinearLayout dup = ui.card(body, getString(R.string.storage_duplicates));
        if (r.duplicates.isEmpty()) ui.footer(dup, getString(R.string.storage_no_dup));
        else {
            n = 0;
            for (StorageManager.DuplicateGroup g : r.duplicates) {
                if (n++ >= 10) break;
                ui.row(dup, g.copies.get(0).path, g.copies.size() + " × " + StorageManager.bytes(g.size)
                        + " · " + getString(R.string.storage_reclaimable, StorageManager.bytes(g.reclaimable())), null);
            }
        }
        LinearLayout prot = ui.card(body, getString(R.string.storage_protected));
        for (String p : r.protectedPaths) ui.footer(prot, "• " + p);
        ui.paragraph(body, getString(R.string.storage_note));
    }
}
