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
    /** This branch's own repository and issue tracker, separate from the upstream attribution. */
    static final String OFFICIAL_REPO = "FollowVocal/F18droid";
    static final String FEEDBACK_URL = "https://github.com/FollowVocal/F18droid/issues";

    private AppInfo() { }

    static String currentVersion(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return v != null ? v : "0";
        } catch (PackageManager.NameNotFoundException e) {
            return "0";
        }
    }

    /** User-facing version label: package versionName "x.y.z-preview" is shown as "x.y.z Preview". */
    static String displayVersion(Context c) {
        String v = currentVersion(c);
        if (v.endsWith("-preview")) {
            return v.substring(0, v.length() - "-preview".length()) + " Preview";
        }
        return v;
    }

    static void open(Context c, String url) {
        try {
            c.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            android.widget.Toast.makeText(c, url, android.widget.Toast.LENGTH_LONG).show();
        }
    }
}
