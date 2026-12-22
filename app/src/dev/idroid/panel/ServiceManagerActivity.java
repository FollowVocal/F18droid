// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Read-only audited launchd service registry (R95 initial UI). No unverified service can be edited. */
public final class ServiceManagerActivity extends Activity {
    private Ui ui;
    private final List<JSONObject> all = new ArrayList<>();
    private final List<JSONObject> shown = new ArrayList<>();
    private EntryAdapter adapter;
    private EditText search;
    private TextView count;
    private String filter = "ALL";
    private int WHITE, GREY;

    private static final String[] FILTERS = {"ALL","CORE","OPTIONAL","ON_DEMAND","EXPERIMENTAL","ISOLATED"};
    private static final int[] FILTER_LABEL_RES = {R.string.service_manager_filter_all,
        R.string.service_manager_filter_core, R.string.service_manager_filter_optional,
        R.string.service_manager_filter_on_demand, R.string.service_manager_filter_experimental,
        R.string.service_manager_filter_isolated};

    @Override protected void onCreate(Bundle saved) {
        Ui.applyTheme(this);
        super.onCreate(saved);
        ui = new Ui(this);
        WHITE = ui.textPrimary; GREY = ui.textSecondary;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        root.setFitsSystemWindows(true);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(12), dp(16), dp(4));
        TextView back = new TextView(this); back.setText("‹"); back.setTextSize(34); back.setTextColor(ui.ok);
        back.setPadding(dp(8), 0, dp(12), dp(4)); back.setContentDescription(getString(R.string.back)); back.setOnClickListener(v -> finish()); bar.addView(back);
        TextView title = new TextView(this); title.setText(R.string.service_manager_title); title.setTextSize(26);
        title.setTextColor(WHITE); title.setTypeface(Typeface.DEFAULT_BOLD); bar.addView(title);
        root.addView(bar);
        TextView note = new TextView(this);
        note.setText(R.string.service_manager_note);
        note.setTextColor(GREY); note.setTextSize(13); note.setPadding(dp(16), dp(4), dp(16), dp(8));
        root.addView(note);
        search = new EditText(this); search.setHint(R.string.service_manager_search_hint); search.setTextColor(WHITE);
        search.setHintTextColor(GREY); search.setSingleLine(true);
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){ applyFilter(); }
            public void afterTextChanged(android.text.Editable s){}
        });
        root.addView(search);
        LinearLayout tabs = new LinearLayout(this); tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(8), dp(4), dp(8), dp(4));
        for (int i = 0; i < FILTERS.length; i++) {
            final String key = FILTERS[i];
            TextView t = new TextView(this); t.setText(FILTER_LABEL_RES[i]); t.setTextSize(12); t.setTextColor(ui.ok);
            t.setPadding(dp(8), dp(6), dp(8), dp(6));
            t.setOnClickListener(v -> { filter = key; applyFilter(); });
            tabs.addView(t);
        }
        root.addView(tabs);
        count = new TextView(this); count.setTextColor(GREY); count.setTextSize(13);
        count.setPadding(dp(16), 0, dp(16), dp(4)); root.addView(count);
        ListView list = new ListView(this); adapter = new EntryAdapter(); list.setAdapter(adapter);
        list.setDividerHeight(1); list.setBackgroundColor(ui.bg);
        list.setOnItemClickListener((p, v, pos, id) -> details(shown.get(pos)));
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        load();
    }

    private void load() {
        try (InputStream in = getResources().openRawResource(R.raw.service_registry_r95)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            JSONObject root = new JSONObject(out.toString("UTF-8"));
            JSONArray arr = root.getJSONArray("services");
            for (int i = 0; i < arr.length(); i++) all.add(arr.getJSONObject(i));
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.service_manager_load_failed, String.valueOf(e.getMessage())), Toast.LENGTH_LONG).show();
        }
        applyFilter();
    }

    private void applyFilter() {
        String q = search == null ? "" : search.getText().toString().trim().toLowerCase();
        shown.clear();
        for (JSONObject s : all) {
            if (!"ALL".equals(filter) && !filter.equals(s.optString("category"))) continue;
            String hay = (s.optString("id") + " " + s.optString("zh") + " " + s.optString("en")).toLowerCase();
            if (!q.isEmpty() && !hay.contains(q)) continue;
            shown.add(s);
        }
        count.setText(getString(R.string.service_manager_count, shown.size(), all.size()));
        adapter.notifyDataSetChanged();
    }

    private void details(JSONObject s) {
        StringBuilder b = new StringBuilder();
        b.append(getString(R.string.service_manager_detail_label, s.optString("id")));
        b.append(getString(R.string.service_manager_detail_category, categoryLabel(s.optString("category"))));
        b.append(getString(R.string.service_manager_detail_registered,
                getString(s.optBoolean("in_current_cache") ? R.string.service_manager_registered
                        : R.string.service_manager_unregistered_disabled)));
        b.append(getString(R.string.service_manager_detail_plist,
                getString(s.optBoolean("plist_file_exists") ? R.string.service_manager_plist_exists
                        : R.string.service_manager_plist_missing)));
        b.append(getString(R.string.service_manager_detail_flags,
                s.optBoolean("orig_run_at_load"), s.optBoolean("orig_keep_alive"),
                s.optBoolean("orig_launch_events")));
        b.append(getString(R.string.service_manager_detail_disabled,
                getString(s.optBoolean("in_fwprep_disabled_list") ? R.string.service_manager_in_disabled_list
                        : R.string.service_manager_no)));
        b.append(getString(R.string.service_manager_runtime_unknown));
        b.append(getString(R.string.service_manager_detail_verified,
                getString(s.optBoolean("device_verified") ? R.string.service_manager_verified
                        : R.string.service_manager_unverified)));
        b.append(getString(R.string.service_manager_detail_editable,
                getString("OPTIONAL".equals(s.optString("category")) ? R.string.service_manager_optional_pending
                        : R.string.service_manager_no)));
        b.append(getString(R.string.service_manager_detail_path, s.optString("plist_path")));
        b.append(getString(R.string.service_manager_readonly_note));
        Dialogs.builder(this).setTitle(s.optString("id"))
            .setMessage(b.toString()).setPositiveButton(R.string.service_manager_close, null).show();
    }

    private String categoryLabel(String c) {
        if ("CORE".equals(c)) return getString(R.string.service_manager_cat_core);
        if ("OPTIONAL".equals(c)) return getString(R.string.service_manager_cat_optional);
        if ("ON_DEMAND".equals(c)) return getString(R.string.service_manager_cat_on_demand);
        if ("EXPERIMENTAL".equals(c)) return getString(R.string.service_manager_cat_experimental);
        if ("ISOLATED".equals(c)) return getString(R.string.service_manager_cat_isolated);
        return c;
    }

    private int dp(float v) { return (int)(v * getResources().getDisplayMetrics().density + 0.5f); }

    private final class EntryAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int p) { return shown.get(p); }
        public long getItemId(int p) { return p; }
        public View getView(int p, View reuse, ViewGroup parent) {
            LinearLayout row = new LinearLayout(ServiceManagerActivity.this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(16), dp(10), dp(16), dp(10));
            JSONObject s = shown.get(p);
            TextView a = new TextView(ServiceManagerActivity.this);
            a.setText(s.optString("id")); a.setTextColor(WHITE); a.setTextSize(15);
            a.setSingleLine(true); a.setEllipsize(TextUtils.TruncateAt.MIDDLE); row.addView(a);
            TextView b = new TextView(ServiceManagerActivity.this);
            String state = getString(s.optBoolean("in_current_cache") ? R.string.service_manager_row_registered
                        : R.string.service_manager_row_unregistered)
                + " · " + getString(s.optBoolean("plist_file_exists") ? R.string.service_manager_row_plist_exists
                        : R.string.service_manager_row_plist_missing)
                + " · " + getString(s.optBoolean("device_verified") ? R.string.service_manager_row_verified
                        : R.string.service_manager_row_unverified);
            b.setText(categoryLabel(s.optString("category")) + " · " + state);
            b.setTextColor(GREY); b.setTextSize(12); row.addView(b);
            return row;
        }
    }
}
