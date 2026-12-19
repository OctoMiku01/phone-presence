package de.mikubeam.phonepresence;

import android.content.Context;
import android.content.pm.PackageManager;

import org.json.JSONObject;

import java.io.IOException;

/**
 * Looks on GitHub whether there is a newer release than the installed one. The app isn't in a
 * store, so nothing else would tell. It only reads the public release list; nothing is sent.
 */
final class Updates {
    static final String RELEASES = "https://github.com/OctoMiku01/phone-presence/releases/latest";
    private static final String API = "https://api.github.com/repos/OctoMiku01/phone-presence/releases/latest";
    /** On opening the app, GitHub is asked at most this often. */
    static final long CHECK_EVERY_MS = 6 * 3_600_000L;

    private Updates() {}

    /** The installed version ("0.4.0"). */
    static String installed(Context context) {
        try {
            String v = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    /** The newest release's version on GitHub ("0.4.0", without the "v"). Network: not on the main thread. */
    static String latest() throws IOException {
        JSONObject release = Website.getJson(API);
        String tag = release.optString("tag_name", "");
        if (tag.isEmpty()) throw new IOException("No release found");
        return tag.startsWith("v") ? tag.substring(1) : tag;
    }

    /** Whether version a is newer than b ("0.10.0" > "0.9.2"). */
    static boolean newer(String a, String b) {
        String[] x = a.split("[.-]");
        String[] y = b.split("[.-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? number(x[i]) : 0;
            int q = i < y.length ? number(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    private static int number(String s) {
        try {
            return Integer.parseInt(s.replaceAll("\\D.*", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
