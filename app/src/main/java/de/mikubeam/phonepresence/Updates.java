package de.mikubeam.phonepresence;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Looks on GitHub whether there is a newer release than the installed one and downloads/installs
 * the release APK directly. The app isn't in a store, so nothing else would tell.
 */
final class Updates {
    static final String RELEASES = "https://github.com/OctoMiku01/phone-presence/releases/latest";
    private static final String API = "https://api.github.com/repos/OctoMiku01/phone-presence/releases/latest";
    /** On opening the app, GitHub is asked at most this often. */
    static final long CHECK_EVERY_MS = 6 * 3_600_000L;

    static final class Release {
        final String version;
        final String apkUrl;

        Release(String version, String apkUrl) {
            this.version = version;
            this.apkUrl = apkUrl == null ? "" : apkUrl;
        }
    }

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

    /** The newest release on GitHub (version without "v", plus .apk asset URL if present). */
    static Release fetchLatest() throws IOException {
        JSONObject release = Website.getJson(API);
        String tag = release.optString("tag_name", "");
        if (tag.isEmpty()) throw new IOException("No release found");
        String version = tag.startsWith("v") ? tag.substring(1) : tag;
        String apkUrl = "";
        JSONArray assets = release.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "").toLowerCase(java.util.Locale.ROOT);
                String url = a.optString("browser_download_url", "");
                if (name.endsWith(".apk") && !url.isEmpty()) {
                    apkUrl = url;
                    break;
                }
            }
        }
        return new Release(version, apkUrl);
    }

    /** The newest release's version on GitHub ("0.4.0", without the "v"). Network: not on the main thread. */
    static String latest() throws IOException {
        return fetchLatest().version;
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

    /** Downloads the release APK with a progress dialog and opens the system package installer. */
    static void downloadAndInstall(Activity activity, String cachedApkUrl, String version) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            new MaterialAlertDialogBuilder(activity)
                    .setTitle("Allow app installs")
                    .setMessage("To install updates inside the app, allow Phone Presence to install unknown apps.")
                    .setPositiveButton("Open settings", (d, w) -> Ui.open(activity,
                            new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + activity.getPackageName()))))
                    .setNeutralButton("Open browser", (d, w) -> Ui.openLink(activity, RELEASES))
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }

        int pad = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, pad / 2);

        TextView label = new TextView(activity);
        label.setText("Preparing download…");
        label.setGravity(Gravity.START);
        box.addView(label);

        LinearProgressIndicator bar = new LinearProgressIndicator(activity);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = pad / 2;
        bar.setLayoutParams(lp);
        bar.setIndeterminate(true);
        bar.setMax(100);
        box.addView(bar);

        boolean[] cancelled = { false };
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle("Downloading update" + (version != null && !version.isEmpty() ? " " + version : ""))
                .setView(box)
                .setNegativeButton("Cancel", (d, w) -> cancelled[0] = true)
                .setCancelable(false)
                .show();

        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                String apkUrl = cachedApkUrl == null ? "" : cachedApkUrl;
                String targetVersion = version == null ? "" : version;
                if (apkUrl.isEmpty()) {
                    Release rel = fetchLatest();
                    apkUrl = rel.apkUrl;
                    targetVersion = rel.version;
                    new Settings(activity).setLatest(rel.version, rel.apkUrl, System.currentTimeMillis());
                }
                if (apkUrl.isEmpty()) {
                    throw new IOException("No APK asset found in latest release");
                }
                if (cancelled[0]) return;

                File dir = new File(activity.getCacheDir(), "updates");
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot create cache folder");
                File[] old = dir.listFiles();
                if (old != null) {
                    for (File f : old) {
                        if (f.getName().endsWith(".apk")) f.delete();
                    }
                }
                String safeVersion = targetVersion.replaceAll("[^a-zA-Z0-9._-]", "_");
                if (safeVersion.isEmpty()) safeVersion = "latest";
                File outFile = new File(dir, "phone-presence-" + safeVersion + ".apk");

                conn = openFollowingRedirects(apkUrl, 5);
                int code = conn.getResponseCode();
                if (code / 100 != 2) throw new IOException("Download answered " + code);
                long total = conn.getContentLengthLong();

                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(outFile)) {
                    byte[] buf = new byte[16 * 1024];
                    long downloaded = 0;
                    int lastPercent = -1;
                    for (int n; (n = in.read(buf)) > 0; ) {
                        if (cancelled[0]) {
                            outFile.delete();
                            return;
                        }
                        out.write(buf, 0, n);
                        downloaded += n;
                        if (total > 0) {
                            int pct = (int) Math.min(100, downloaded * 100 / total);
                            if (pct != lastPercent) {
                                lastPercent = pct;
                                long dMb = downloaded;
                                activity.runOnUiThread(() -> {
                                    if (!dialog.isShowing()) return;
                                    bar.setIndeterminate(false);
                                    bar.setProgressCompat(pct, false);
                                    label.setText(pct + "%  (" + formatBytes(dMb) + " / " + formatBytes(total) + ")");
                                });
                            }
                        } else {
                            long dMb = downloaded;
                            activity.runOnUiThread(() -> {
                                if (!dialog.isShowing()) return;
                                label.setText("Downloaded " + formatBytes(dMb));
                            });
                        }
                    }
                }

                if (!outFile.exists() || outFile.length() == 0) {
                    throw new IOException("Downloaded file is empty");
                }
                if (cancelled[0]) {
                    outFile.delete();
                    return;
                }

                activity.runOnUiThread(() -> {
                    if (dialog.isShowing()) dialog.dismiss();
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    installApk(activity, outFile);
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (dialog.isShowing()) dialog.dismiss();
                    if (cancelled[0] || activity.isFinishing() || activity.isDestroyed()) return;
                    Toast.makeText(activity, "Download failed, opening GitHub…", Toast.LENGTH_LONG).show();
                    Ui.openLink(activity, RELEASES);
                });
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    private static HttpURLConnection openFollowingRedirects(String urlStr, int maxRedirects) throws IOException {
        String current = urlStr;
        for (int i = 0; i <= maxRedirects; i++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(60_000);
            conn.setRequestProperty("User-Agent", "phone-presence");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) throw new IOException("Broken redirect");
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    private static void installApk(Activity activity, File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".fileprovider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(activity, "Cannot launch installer, opening GitHub…", Toast.LENGTH_LONG).show();
            Ui.openLink(activity, RELEASES);
        }
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(java.util.Locale.ROOT, "%.0f KB", kb);
        return String.format(java.util.Locale.ROOT, "%.1f MB", kb / 1024.0);
    }
}
