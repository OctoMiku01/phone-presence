package de.mikubeam.phonepresence;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The app's settings and a few remembered states, kept in the app's private storage. */
final class Settings {
    static final String DEFAULT_URL = "https://mikubeam.de";
    /** Known video apps: on by default, and listed in Settings when installed. Music apps are left
     *  out on purpose: songs come from the scrobbler (Pano Scrobbler). */
    static final List<String> VIDEO_APPS = Arrays.asList(
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "app.morphe.android.youtube",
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
    /** Gone from the media controls this long (notification swiped away, app closed) = stopped. */
    static final long GONE_MS = 60_000;
    /** Choices for how long a paused video stays on the website (0 = until it is closed). */
    static final long[] PAUSE_CHOICES = { 60_000, 300_000, 600_000, 1_800_000, 3_600_000, 0 };
    static final String[] PAUSE_NAMES = { "1 minute", "5 minutes", "10 minutes", "30 minutes", "1 hour", "Always" };
    /** While a video plays or is paused, the website hears from the app this often (it drops a row
     *  it hasn't heard of for 3 minutes). */
    static final long HEARTBEAT_MS = 60_000;

    /** Maximum number of recent status entries stored in SharedPreferences. */
    static final int MAX_STATUS_LOG = 12;

    private final SharedPreferences prefs;
    private Set<String> seenCache;
    private String hideText;
    private List<String> hideRawWords;
    private List<String> hideWords;

    Settings(Context context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    // ---------- Website ----------

    String url() {
        String url = prefs.getString("url", DEFAULT_URL).trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        return url.isEmpty() ? DEFAULT_URL : url;
    }

    String token() { return prefs.getString("token", "").trim(); }

    void setWebsite(String url, String token) {
        prefs.edit()
                .putString("url", url.trim().isEmpty() ? DEFAULT_URL : url.trim())
                .putString("token", token.trim())
                .apply();
    }

    /** When the website last took an update (ms since 1970), 0 = never. */
    long lastOk() { return prefs.getLong("lastOk", 0); }

    void setLastOk(long when) { prefs.edit().putLong("lastOk", when).apply(); }

    // ---------- Apps ----------

    /** The apps whose playback counts (package names). Stored one per line, as before v0.4. */
    Set<String> apps() {
        Set<String> apps = new HashSet<>();
        String text = prefs.getString("apps", null);
        if (text == null) return new HashSet<>(VIDEO_APPS);
        for (String line : text.split("[\\s,]+")) if (!line.isEmpty()) apps.add(line);
        return apps;
    }

    void setApp(String pkg, boolean on) {
        Set<String> apps = apps();
        if (on) apps.add(pkg); else apps.remove(pkg);
        prefs.edit().putString("apps", String.join("\n", apps)).apply();
    }

    /** Apps seen with a media session (anything that played something), for the list in Settings. */
    Set<String> seen() {
        if (seenCache == null) seenCache = new HashSet<>(prefs.getStringSet("seen", new HashSet<>()));
        return seenCache;
    }

    void addSeen(String pkg) {
        if (seen().add(pkg)) prefs.edit().putStringSet("seen", new HashSet<>(seenCache)).apply();
    }

    // ---------- Sharing and hiding ----------

    boolean paused() { return prefs.getBoolean("paused", false); }

    void setPaused(boolean paused) { prefs.edit().putBoolean("paused", paused).apply(); }

    /** Epoch ms until which sharing is snoozed (0 = not snoozed). */
    long snoozeUntil() { return prefs.getLong("snoozeUntil", 0); }

    void setSnoozeUntil(long untilMs) { prefs.edit().putLong("snoozeUntil", Math.max(0, untilMs)).apply(); }

    /** True if permanently paused or currently within a snooze window. */
    boolean isPausedOrSnoozed() {
        return paused() || snoozeUntil() > System.currentTimeMillis();
    }

    /** Clears snooze if it has already expired; returns true if it was cleared. */
    boolean clearExpiredSnooze() {
        long until = snoozeUntil();
        if (until > 0 && until <= System.currentTimeMillis()) {
            setSnoozeUntil(0);
            return true;
        }
        return false;
    }

    /** Paused longer than this counts as stopped; 0 = a paused video stays until it is closed. */
    long pauseMs() { return prefs.getLong("pauseMs", 600_000); }

    void setPauseMs(long ms) { prefs.edit().putLong("pauseMs", ms).apply(); }

    String hideText() { return prefs.getString("hide", ""); }

    void setHide(String text) { prefs.edit().putString("hide", text.trim()).apply(); }

    /** Configured hide words/channels, preserving original casing. */
    List<String> hideWords() {
        List<String> out = new ArrayList<>();
        for (String line : hideText().split("\n")) {
            String w = line.trim();
            if (!w.isEmpty()) out.add(w);
        }
        return out;
    }

    /** Adds a word/channel to the hide list (case-insensitive dedupe). Returns true if added. */
    boolean addHideWord(String word) {
        String clean = word == null ? "" : word.trim();
        if (clean.isEmpty()) return false;
        String lower = clean.toLowerCase(Locale.ROOT);
        List<String> list = hideWords();
        for (String existing : list) {
            if (existing.toLowerCase(Locale.ROOT).equals(lower)) return false;
        }
        list.add(clean);
        prefs.edit().putString("hide", String.join("\n", list)).apply();
        return true;
    }

    /** Removes a word/channel from the hide list (case-insensitive). Returns true if removed. */
    boolean removeHideWord(String word) {
        if (word == null) return false;
        String lower = word.trim().toLowerCase(Locale.ROOT);
        List<String> list = hideWords();
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).toLowerCase(Locale.ROOT).equals(lower)) {
                list.remove(i);
                removed = true;
            }
        }
        if (removed) prefs.edit().putString("hide", String.join("\n", list)).apply();
        return removed;
    }

    /** Returns the matching hide word if the title or channel matches, else null. */
    synchronized String hiddenMatch(String title, String channel) {
        String text = hideText();
        if (!text.equals(hideText)) {
            hideText = text;
            hideRawWords = new ArrayList<>();
            hideWords = new ArrayList<>();
            for (String line : text.split("\n")) {
                String raw = line.trim();
                if (!raw.isEmpty()) {
                    hideRawWords.add(raw);
                    hideWords.add(raw.toLowerCase(Locale.ROOT));
                }
            }
        }
        if (hideWords.isEmpty()) return null;
        String t = ((title == null ? "" : title) + "\n" + (channel == null ? "" : channel)).toLowerCase(Locale.ROOT);
        for (int i = 0; i < hideWords.size(); i++) {
            if (t.contains(hideWords.get(i))) return hideRawWords.get(i);
        }
        return null;
    }

    /** Whether the title or channel contains a word from the hide list (case doesn't matter). */
    boolean hidden(String title, String channel) {
        return hiddenMatch(title, channel) != null;
    }

    /** Whether the Quick Settings tile is added (the tile reports it). */
    boolean tileAdded() { return prefs.getBoolean("tile", false); }

    void setTileAdded(boolean added) { prefs.edit().putBoolean("tile", added).apply(); }

    /** Android asks for a permission only twice; after that the button opens the settings page. */
    boolean askedNotifications() { return prefs.getBoolean("askedNotifications", false); }

    void setAskedNotifications() { prefs.edit().putBoolean("askedNotifications", true).apply(); }

    // ---------- Status and updates ----------

    String status() { return prefs.getString("status", ""); }

    void setStatus(String status) { prefs.edit().putString("status", status).apply(); }

    /** Recent timestamped status entries (newest first). */
    List<String> statusLog() {
        List<String> out = new ArrayList<>();
        String raw = prefs.getString("statusLog", "");
        if (raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            if (!line.isEmpty()) out.add(line);
        }
        return out;
    }

    void appendStatusLog(String entry) {
        if (entry == null || entry.trim().isEmpty()) return;
        String clean = entry.replace('\n', ' ').trim();
        List<String> list = statusLog();
        list.add(0, clean);
        if (list.size() > MAX_STATUS_LOG) list = list.subList(0, MAX_STATUS_LOG);
        prefs.edit().putString("statusLog", String.join("\n", list)).apply();
    }

    void clearStatusLog() {
        prefs.edit().remove("statusLog").apply();
    }

    /** The newest version on GitHub as last seen ("0.4.0"), its APK URL, and when that was checked. */
    String latestVersion() { return prefs.getString("latest", ""); }

    String latestApkUrl() { return prefs.getString("latestApkUrl", ""); }

    long latestCheckedAt() { return prefs.getLong("latestAt", 0); }

    void setLatest(String version, String apkUrl, long when) {
        prefs.edit()
                .putString("latest", version)
                .putString("latestApkUrl", apkUrl == null ? "" : apkUrl)
                .putLong("latestAt", when)
                .apply();
    }

    // ---------- Discord fallback (local only) ----------

    static final String[] DISCORD_MODES = { "auto", "force", "off" };
    static final String[] DISCORD_MODE_NAMES = { "Auto", "Force On", "Off" };

    String discordMode() {
        String m = prefs.getString("discordMode", "auto").trim().toLowerCase(Locale.ROOT);
        if ("force".equals(m) || "off".equals(m)) return m;
        return "auto";
    }

    void setDiscordMode(String mode) {
        prefs.edit().putString("discordMode", mode == null ? "auto" : mode.trim().toLowerCase(Locale.ROOT)).apply();
    }

    String discordClientId() { return prefs.getString("discordClientId", "").trim(); }
    String discordWatchingClientId() { return prefs.getString("discordWatchingClientId", "").trim(); }
    String discordBotToken() { return prefs.getString("discordBotToken", "").trim(); }
    String discordUserId() { return prefs.getString("discordUserId", "").trim(); }

    void setDiscordCredentials(String clientId, String watchingClientId, String botToken, String userId) {
        prefs.edit()
                .putString("discordClientId", clientId == null ? "" : clientId.trim())
                .putString("discordWatchingClientId", watchingClientId == null ? "" : watchingClientId.trim())
                .putString("discordBotToken", botToken == null ? "" : botToken.trim())
                .putString("discordUserId", userId == null ? "" : userId.trim())
                .apply();
    }

    boolean discordMusicEnabled() { return prefs.getBoolean("discordMusic", true); }
    boolean discordWatchingEnabled() { return prefs.getBoolean("discordWatching", true); }
    boolean discordGamesEnabled() { return prefs.getBoolean("discordGames", true); }
    boolean discordSpotifyStepAside() { return prefs.getBoolean("discordSpotifyStepAside", true); }

    void setDiscordMusicEnabled(boolean on) { prefs.edit().putBoolean("discordMusic", on).apply(); }
    void setDiscordWatchingEnabled(boolean on) { prefs.edit().putBoolean("discordWatching", on).apply(); }
    void setDiscordGamesEnabled(boolean on) { prefs.edit().putBoolean("discordGames", on).apply(); }
    void setDiscordSpotifyStepAside(boolean on) { prefs.edit().putBoolean("discordSpotifyStepAside", on).apply(); }

    String discordAccessToken() { return prefs.getString("discordAccessToken", ""); }
    String discordRefreshToken() { return prefs.getString("discordRefreshToken", ""); }
    long discordTokenExpiresAt() { return prefs.getLong("discordTokenExpiresAt", 0); }
    String discordOAuthClientId() {
        String id = prefs.getString("discordOAuthClientId", "").trim();
        return id.isEmpty() ? discordClientId() : id;
    }

    void setDiscordOAuthTokens(String clientId, String accessToken, String refreshToken, long expiresAtMs) {
        prefs.edit()
                .putString("discordOAuthClientId", clientId == null ? "" : clientId.trim())
                .putString("discordAccessToken", accessToken == null ? "" : accessToken)
                .putString("discordRefreshToken", refreshToken == null ? "" : refreshToken)
                .putLong("discordTokenExpiresAt", expiresAtMs)
                .apply();
    }

    void clearDiscordOAuthTokens() {
        prefs.edit()
                .remove("discordAccessToken")
                .remove("discordRefreshToken")
                .remove("discordTokenExpiresAt")
                .remove("discordPkceVerifier")
                .remove("discordPkceState")
                .apply();
    }

    void setDiscordPkce(String verifier, String state, String clientId) {
        prefs.edit()
                .putString("discordPkceVerifier", verifier)
                .putString("discordPkceState", state)
                .putString("discordOAuthClientId", clientId)
                .apply();
    }

    String discordPkceVerifier() { return prefs.getString("discordPkceVerifier", ""); }
    String discordPkceState() { return prefs.getString("discordPkceState", ""); }

    boolean discordOAuthConnected() {
        return !discordAccessToken().isEmpty() || !discordRefreshToken().isEmpty();
    }

    boolean discordMusicConfigured() { return !discordClientId().isEmpty() && discordOAuthConnected(); }
    boolean discordWatchingConfigured() { return !discordWatchingClientId().isEmpty() && discordOAuthConnected(); }
    boolean discordGamesConfigured() { return !discordBotToken().isEmpty() && !discordUserId().isEmpty(); }
    boolean discordAnyConfigured() { return discordMusicConfigured() || discordWatchingConfigured() || discordGamesConfigured(); }
}
