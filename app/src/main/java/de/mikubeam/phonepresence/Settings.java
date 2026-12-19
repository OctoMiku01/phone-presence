package de.mikubeam.phonepresence;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

/** The app's settings and the last status line, kept in the app's private storage. */
final class Settings {
    static final String DEFAULT_URL = "https://mikubeam.de";
    /** Video apps whose playback counts as "Watching". Music apps are left out on purpose: songs
     *  come from the scrobbler (Pano Scrobbler). */
    static final String DEFAULT_APPS = String.join("\n",
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "org.schabi.newpipe",
            "com.netflix.mediaclient",
            "tv.twitch.android.app",
            "com.crunchyroll.crunchyroid",
            "com.disney.disneyplus",
            "com.amazon.avod.thirdpartyclient");

    /** A video counts once it has played this long (no previews or quick looks). */
    static final long MIN_PLAY_MS = 20_000;
    /** Anything shorter is left out: Shorts, ads, clips. */
    static final long MIN_LENGTH_MS = 90_000;
    /** Paused longer than this counts as stopped. */
    static final long PAUSE_MS = 60_000;
    /** While a video plays, the website hears from the app this often. */
    static final long HEARTBEAT_MS = 60_000;

    private final SharedPreferences prefs;

    Settings(Context context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    String url() {
        String url = prefs.getString("url", DEFAULT_URL).trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        return url;
    }

    String token() { return prefs.getString("token", "").trim(); }

    String appsText() { return prefs.getString("apps", DEFAULT_APPS); }

    Set<String> apps() {
        Set<String> apps = new HashSet<>();
        for (String line : appsText().split("[\\s,]+")) if (!line.isEmpty()) apps.add(line);
        return apps;
    }

    boolean paused() { return prefs.getBoolean("paused", false); }

    void save(String url, String token, String apps, boolean paused) {
        prefs.edit()
                .putString("url", url.trim().isEmpty() ? DEFAULT_URL : url.trim())
                .putString("token", token.trim())
                .putString("apps", apps.trim().isEmpty() ? DEFAULT_APPS : apps.trim())
                .putBoolean("paused", paused)
                .apply();
    }

    String status() { return prefs.getString("status", ""); }

    void setStatus(String status) {
        prefs.edit().putString("status", status).apply();
    }
}
