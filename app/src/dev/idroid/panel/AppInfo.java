// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;

/**
 * Attribution and package metadata. This is an unofficial, non-commercial research branch
 * based on tiann/iDroid; the About page keeps the upstream source-code link and license
 * notices, with no update checker or network calls to upstream release services.
 */
final class AppInfo {
    static final String UPSTREAM_REPO = "tiann/iDroid";
    static final String SOURCE = "https://github.com/" + UPSTREAM_REPO;

    private AppInfo() { }

    static String currentVersion(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return v != null ? v : "0";
        } catch (PackageManager.NameNotFoundException e) {
            return "0";
        }
    }

    static void open(Context c, String url) {
        try {
            c.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            android.widget.Toast.makeText(c, url, android.widget.Toast.LENGTH_LONG).show();
        }
    }
}
