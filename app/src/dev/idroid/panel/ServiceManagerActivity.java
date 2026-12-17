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
    private static final String[] FILTER_LABELS = {"全部","核心保护","可选本地(待验证)","按需","实验","隔离"};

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
        back.setPadding(dp(8), 0, dp(12), dp(4)); back.setOnClickListener(v -> finish()); bar.addView(back);
        TextView title = new TextView(this); title.setText("系统服务管理"); title.setTextSize(26);
        title.setTextColor(WHITE); title.setTypeface(Typeface.DEFAULT_BOLD); bar.addView(title);
        root.addView(bar);
        TextView note = new TextView(this);
        note.setText("只读审计视图 · 22G100 · 未完成依赖与实机验证的服务不提供开关。配置修改需 Guest 停止后由启动流程应用。");
        note.setTextColor(GREY); note.setTextSize(13); note.setPadding(dp(16), dp(4), dp(16), dp(8));
        root.addView(note);
        search = new EditText(this); search.setHint("搜索中文名或原始 Label"); search.setTextColor(WHITE);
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
            TextView t = new TextView(this); t.setText(FILTER_LABELS[i]); t.setTextSize(12); t.setTextColor(ui.ok);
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
            Toast.makeText(this, "注册表读取失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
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
        count.setText("显示 " + shown.size() + " / 共 " + all.size() + " 项 · 未验证服务仅可查看");
        adapter.notifyDataSetChanged();
    }

    private void details(JSONObject s) {
        StringBuilder b = new StringBuilder();
        b.append("原始 Label: ").append(s.optString("id")).append("\n");
        b.append("分类: ").append(categoryLabel(s.optString("category"))).append("\n");
        b.append("当前注册状态: ").append(s.optBoolean("in_current_cache") ? "已注册" : "未注册/禁用").append("\n");
        b.append("plist 文件: ").append(s.optBoolean("plist_file_exists") ? "存在" : "缺失（不可误报为已恢复）").append("\n");
        b.append("原始 RunAtLoad/KeepAlive/LaunchEvents: ")
         .append(s.optBoolean("orig_run_at_load")).append(" / ")
         .append(s.optBoolean("orig_keep_alive")).append(" / ")
         .append(s.optBoolean("orig_launch_events")).append("\n");
        b.append("历史裁切登记: ").append(s.optBoolean("in_fwprep_disabled_list") ? "在 fwprep disabled 列表" : "否").append("\n");
        b.append("运行状态: 未知（当前版本未接入 Guest 进程查询）\n");
        b.append("实机验证: ").append(s.optBoolean("device_verified") ? "已通过" : "未验证").append("\n");
        b.append("是否允许用户修改: ").append(s.optString("category").equals("OPTIONAL") ? "待单项实机验证后才开放" : "否").append("\n");
        b.append("原始路径: ").append(s.optString("plist_path")).append("\n");
        b.append("\n当前为只读审计界面，不提供任意 launchctl 命令或受保护服务开关。");
        new android.app.AlertDialog.Builder(this).setTitle(s.optString("id"))
            .setMessage(b.toString()).setPositiveButton("关闭", null).show();
    }

    private static String categoryLabel(String c) {
        if ("CORE".equals(c)) return "核心保护 CORE";
        if ("OPTIONAL".equals(c)) return "可选本地 OPTIONAL";
        if ("ON_DEMAND".equals(c)) return "按需 ON_DEMAND";
        if ("EXPERIMENTAL".equals(c)) return "实验 EXPERIMENTAL";
        if ("ISOLATED".equals(c)) return "隔离 ISOLATED";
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
            String state = (s.optBoolean("in_current_cache") ? "已注册" : "未注册")
                + (s.optBoolean("plist_file_exists") ? " · plist存在" : " · plist缺失")
                + (s.optBoolean("device_verified") ? " · 已实机验证" : " · 未验证");
            b.setText(categoryLabel(s.optString("category")) + " · " + state);
            b.setTextColor(GREY); b.setTextSize(12); row.addView(b);
            return row;
        }
    }
}
