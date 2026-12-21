package de.mikubeam.phonepresence;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** HTTP helpers for phone-presence's Discord fallback (leader lease, music, watching, games, covers). */
final class DiscordSite {
    private static final Map<String, String> APP_ICON_CACHE = new HashMap<>();
    private static final Map<String, TrackMeta> META_CACHE = new HashMap<>();
    private static final long RETRY_META_MS = 5 * 60_000L;

    private static final Pattern BRACKETS = Pattern.compile("[(\\[（【].*?[)\\]）】]");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern ARTIST_SPLIT = Pattern.compile("\\s*(?:&|,|、|/|×|\\bx\\b|\\bfeat\\.?|\\bft\\.?|\\bwith\\b|\\bmit\\b)\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIANT = Pattern.compile("remix|\\bmix\\b|\\blive\\b|\\bver\\b|version|\\bedit\\b|instrumental|acoustic|cover|off ?vocal|karaoke|ライブ|リミックス", Pattern.CASE_INSENSITIVE);

    private DiscordSite() {}

    static final class LeaderResult {
        final String leader;
        final boolean isLeader;
        final boolean supported;

        LeaderResult(String leader, boolean isLeader, boolean supported) {
            this.leader = leader;
            this.isLeader = isLeader;
            this.supported = supported;
        }
    }

    static final class TrackInfo {
        final String name, artist, album, url, cover;
        final long durationMs, startedAtMs, effectiveStartMs;

        TrackInfo(String name, String artist, String album, String url, String cover,
                  long durationMs, long startedAtMs, long effectiveStartMs) {
            this.name = name;
            this.artist = artist;
            this.album = album;
            this.url = url;
            this.cover = cover;
            this.durationMs = durationMs;
            this.startedAtMs = startedAtMs;
            this.effectiveStartMs = effectiveStartMs;
        }
    }

    static final class VideoInfo {
        final String title, channel, thumb, device;
        final long startMs, positionMs, durationMs;
        final boolean paused;

        VideoInfo(String title, String channel, long startMs, String thumb,
                  long positionMs, long durationMs, boolean paused, String device) {
            this.title = title;
            this.channel = channel;
            this.startMs = startMs;
            this.thumb = thumb;
            this.positionMs = positionMs;
            this.durationMs = durationMs;
            this.paused = paused;
            this.device = device;
        }
    }

    static final class GameInfo {
        final String name, details, state, icon;
        final long startMs;

        GameInfo(String name, String details, String state, long startMs, String icon) {
            this.name = name;
            this.details = details;
            this.state = state;
            this.startMs = startMs;
            this.icon = icon;
        }
    }

    private static final class TrackMeta {
        final long durationMs;
        final String cover;
        final long retryAtMs;

        TrackMeta(long durationMs, String cover, long retryAtMs) {
            this.durationMs = durationMs;
            this.cover = cover;
            this.retryAtMs = retryAtMs;
        }
    }

    static LeaderResult reportLeader(String siteUrl, String token, String role, boolean active) throws IOException {
        try {
            JSONObject body = new JSONObject().put("role", role).put("active", active);
            HttpURLConnection conn = open(siteUrl + "/api/discord-leader", "POST", token, 10_000);
            try {
                writeBody(conn, body.toString());
                int code = conn.getResponseCode();
                if (code == 404 || code == 405) return new LeaderResult(null, false, false);
                if (code / 100 != 2) throw new IOException("leader HTTP " + code);
                JSONObject json = new JSONObject(read(conn.getInputStream()));
                String leader = json.isNull("leader") ? null : json.optString("leader", null);
                return new LeaderResult(leader, json.optBoolean("isLeader", false), true);
            } finally {
                conn.disconnect();
            }
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    static TrackInfo fetchNowPlaying(String siteUrl, String token) throws IOException {
        HttpURLConnection conn = open(siteUrl + "/api/now-playing", "GET", token, 10_000);
        try {
            int code = conn.getResponseCode();
            if (code / 100 != 2) throw new IOException("now-playing HTTP " + code);
            JSONObject root = new JSONObject(read(conn.getInputStream()));
            JSONObject track = root.optJSONObject("track");
            if (track == null || !track.optBoolean("playing", false)) return null;
            String name = optStr(track, "name");
            String artist = optStr(track, "artist");
            if (name == null || artist == null) return null;
            String album = optStr(track, "album");
            String url = optStr(track, "url");
            long duration = track.optLong("duration", 0);
            long startedAt = track.optLong("startedAt", 0);
            TrackMeta meta = getTrackMeta(siteUrl, token, artist, name, duration);
            long now = System.currentTimeMillis();
            long effStart = (startedAt > 0 && startedAt <= now + 60_000L && startedAt > now - 6 * 3_600_000L)
                    ? Math.min(startedAt, now) : now;
            return new TrackInfo(name, artist, album, url, meta.cover, meta.durationMs, startedAt, effStart);
        } catch (JSONException e) {
            throw new IOException(e);
        } finally {
            conn.disconnect();
        }
    }

    static VideoInfo fetchNowWatching(String siteUrl, String token) throws IOException {
        HttpURLConnection conn = open(siteUrl + "/api/watching-now", "GET", token, 10_000);
        try {
            int code = conn.getResponseCode();
            if (code / 100 != 2) throw new IOException("watching-now HTTP " + code);
            JSONObject root = new JSONObject(read(conn.getInputStream()));
            JSONObject item = root.optJSONObject("item");
            if (item == null) return null;
            String title = optStr(item, "title");
            if (title == null) return null;
            String channel = optStr(item, "channel");
            long start = item.optLong("start", 0);
            String thumb = optStr(item, "thumb");
            if (thumb != null && !thumb.startsWith("https://")) thumb = null;
            long position = item.has("position") && !item.isNull("position") ? item.optLong("position", -1) : -1;
            long duration = item.has("duration") && !item.isNull("duration") ? item.optLong("duration", 0) : 0;
            boolean paused = item.optBoolean("paused", false);
            String device = optStr(item, "device");
            if (!"pc".equals(device) && !"phone".equals(device)) device = null;
            return new VideoInfo(title, channel, start, thumb, position, duration, paused, device);
        } catch (JSONException e) {
            throw new IOException(e);
        } finally {
            conn.disconnect();
        }
    }

    static void pushPresence(String siteUrl, String token, String status, List<GameInfo> games) throws IOException {
        try {
            JSONArray arr = new JSONArray();
            for (GameInfo g : games) {
                JSONObject o = new JSONObject();
                o.put("name", g.name);
                o.put("details", g.details == null ? JSONObject.NULL : g.details);
                o.put("state", g.state == null ? JSONObject.NULL : g.state);
                o.put("start", g.startMs);
                o.put("icon", g.icon == null ? JSONObject.NULL : g.icon);
                arr.put(o);
            }
            JSONObject payload = new JSONObject().put("status", status).put("games", arr);
            HttpURLConnection conn = open(siteUrl + "/api/presence", "POST", token, 10_000);
            try {
                writeBody(conn, payload.toString());
                int code = conn.getResponseCode();
                if (code / 100 != 2) throw new IOException("presence HTTP " + code);
            } finally {
                conn.disconnect();
            }
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    static synchronized String fetchDiscordAppIcon(String appId) {
        if (APP_ICON_CACHE.containsKey(appId)) return APP_ICON_CACHE.get(appId);
        try {
            HttpURLConnection conn = open("https://discord.com/api/v10/applications/" + enc(appId) + "/rpc", "GET", null, 5_000);
            try {
                int code = conn.getResponseCode();
                if (code == 200) {
                    JSONObject json = new JSONObject(read(conn.getInputStream()));
                    String icon = optStr(json, "icon");
                    String url = icon != null ? "https://cdn.discordapp.com/app-icons/" + appId + "/" + icon + ".png?size=128" : null;
                    APP_ICON_CACHE.put(appId, url);
                    return url;
                }
                if (code == 404) APP_ICON_CACHE.put(appId, null);
            } finally {
                conn.disconnect();
            }
        } catch (Exception ignored) {}
        return null;
    }

    static String testDiscord(String clientId, String watchClientId, String botToken) throws IOException {
        if (botToken == null || botToken.trim().isEmpty()) throw new IOException("Enter the bot token first");
        String botName;
        HttpURLConnection conn = open("https://discord.com/api/v10/users/@me", "GET", null, 10_000);
        try {
            conn.setRequestProperty("Authorization", "Bot " + botToken.trim());
            int code = conn.getResponseCode();
            if (code == 401) throw new IOException("Bot token is invalid (401)");
            if (code / 100 != 2) throw new IOException("Bot check HTTP " + code);
            JSONObject json = new JSONObject(read(conn.getInputStream()));
            botName = json.optString("username", "ok");
        } catch (JSONException e) {
            throw new IOException(e);
        } finally {
            conn.disconnect();
        }
        String musicApp = (clientId == null || clientId.trim().isEmpty()) ? "(not set)" : fetchAppName(clientId.trim());
        String watchApp = (watchClientId == null || watchClientId.trim().isEmpty()) ? null : fetchAppName(watchClientId.trim());
        return "Bot: " + botName + " · Music: " + musicApp + (watchApp != null ? " · Watch: " + watchApp : "");
    }

    private static String fetchAppName(String appId) {
        try {
            HttpURLConnection conn = open("https://discord.com/api/v10/applications/" + enc(appId) + "/rpc", "GET", null, 5_000);
            try {
                int code = conn.getResponseCode();
                if (code / 100 != 2) return "HTTP " + code;
                JSONObject json = new JSONObject(read(conn.getInputStream()));
                return json.optString("name", "ok");
            } finally {
                conn.disconnect();
            }
        } catch (Exception e) {
            return "unreachable";
        }
    }

    private static TrackMeta getTrackMeta(String siteUrl, String token, String artist, String name, long reportedDur) {
        String key = (artist + "|" + name).toLowerCase(Locale.ROOT);
        synchronized (META_CACHE) {
            TrackMeta cached = META_CACHE.get(key);
            if (cached != null && (cached.retryAtMs == 0 || cached.retryAtMs > System.currentTimeMillis())) return cached;
        }
        String[] siteCover = fetchSiteCover(siteUrl, token, artist, name);
        boolean ok = "1".equals(siteCover[0]);
        String cover = siteCover[1];
        if (!ok) {
            cover = itunesCover(artist, name);
            if (cover != null) reportCoverQuietly(siteUrl, token, artist, name, cover);
        }
        long dur = reportedDur > 0 ? reportedDur : searchDuration(artist, name);
        long retryAt = (!ok && cover == null) ? System.currentTimeMillis() + RETRY_META_MS : 0;
        TrackMeta meta = new TrackMeta(dur, cover, retryAt);
        synchronized (META_CACHE) {
            if (META_CACHE.size() > 300) META_CACHE.clear();
            META_CACHE.put(key, meta);
        }
        return meta;
    }

    private static String[] fetchSiteCover(String siteUrl, String token, String artist, String name) {
        try {
            String url = siteUrl + "/api/cover?artist=" + enc(artist) + "&track=" + enc(name);
            HttpURLConnection conn = open(url, "GET", token, 8_000);
            try {
                if (conn.getResponseCode() / 100 != 2) return new String[]{"0", null};
                JSONObject json = new JSONObject(read(conn.getInputStream()));
                String c = optStr(json, "url");
                return new String[]{"1", c != null && c.startsWith("https://") ? c : null};
            } finally {
                conn.disconnect();
            }
        } catch (Exception e) {
            return new String[]{"0", null};
        }
    }

    private static void reportCoverQuietly(String siteUrl, String token, String artist, String name, String coverUrl) {
        try {
            JSONObject body = new JSONObject().put("artist", artist).put("track", name).put("url", coverUrl);
            HttpURLConnection conn = open(siteUrl + "/api/cover", "POST", token, 8_000);
            try {
                writeBody(conn, body.toString());
                conn.getResponseCode();
            } finally {
                conn.disconnect();
            }
        } catch (Exception ignored) {}
    }

    private static String itunesCover(String artist, String name) {
        try {
            String url = "https://itunes.apple.com/search?term=" + enc(artist + " " + name) + "&entity=song&limit=10&country=JP";
            HttpURLConnection conn = open(url, "GET", null, 5_000);
            try {
                if (conn.getResponseCode() != 200) return null;
                JSONArray results = new JSONObject(read(conn.getInputStream())).optJSONArray("results");
                if (results == null) return null;
                for (int i = 0; i < results.length(); i++) {
                    JSONObject r = results.optJSONObject(i);
                    if (r != null && sameSong(artist, name, optStr(r, "artistName"), optStr(r, "trackName"))) {
                        String art = optStr(r, "artworkUrl100");
                        if (art != null) return art.replace("/100x100bb.", "/512x512bb.");
                    }
                }
            } finally {
                conn.disconnect();
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static long searchDuration(String artist, String name) {
        try {
            String term = enc(artist + " " + name);
            HttpURLConnection conn = open("https://itunes.apple.com/search?term=" + term + "&entity=song&limit=5&country=JP", "GET", null, 5_000);
            try {
                if (conn.getResponseCode() == 200) {
                    JSONArray results = new JSONObject(read(conn.getInputStream())).optJSONArray("results");
                    if (results != null) {
                        for (int i = 0; i < results.length(); i++) {
                            JSONObject r = results.optJSONObject(i);
                            if (r != null && sameSong(artist, name, optStr(r, "artistName"), optStr(r, "trackName"))) {
                                long ms = r.optLong("trackTimeMillis", 0);
                                if (ms > 0) return ms;
                            }
                        }
                    }
                }
            } finally {
                conn.disconnect();
            }
            HttpURLConnection dz = open("https://api.deezer.com/search?limit=5&q=" + term, "GET", null, 5_000);
            try {
                if (dz.getResponseCode() == 200) {
                    JSONArray results = new JSONObject(read(dz.getInputStream())).optJSONArray("data");
                    if (results != null) {
                        for (int i = 0; i < results.length(); i++) {
                            JSONObject r = results.optJSONObject(i);
                            if (r == null) continue;
                            JSONObject art = r.optJSONObject("artist");
                            if (sameSong(artist, name, art != null ? optStr(art, "name") : null, optStr(r, "title"))) {
                                long sec = r.optLong("duration", 0);
                                if (sec > 0) return sec * 1000L;
                            }
                        }
                    }
                }
            } finally {
                dz.disconnect();
            }
        } catch (Exception ignored) {}
        return 0;
    }

    private static String normalize(String s) {
        if (s == null || s.isEmpty()) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        n = BRACKETS.matcher(n).replaceAll("");
        return NON_WORD.matcher(n).replaceAll("");
    }

    private static boolean sameSong(String artist, String name, String otherArtist, String otherName) {
        String normName = normalize(name);
        if (normName.isEmpty() || !normName.equals(normalize(otherName))) return false;
        if (VARIANT.matcher(otherName == null ? "" : otherName).find() && !VARIANT.matcher(name == null ? "" : name).find()) return false;
        String theirs = normalize(otherArtist);
        if (theirs.isEmpty()) return false;
        for (String part : ARTIST_SPLIT.split(artist == null ? "" : artist)) {
            String np = normalize(part);
            if (!np.isEmpty() && (theirs.contains(np) || np.contains(theirs))) return true;
        }
        return false;
    }

    private static HttpURLConnection open(String url, String method, String bearer, int timeoutMs) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("User-Agent", "phone-presence-discord-fallback");
        if (bearer != null && !bearer.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + bearer);
        }
        return conn;
    }

    private static void writeBody(HttpURLConnection conn, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(bytes.length);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        try (OutputStream out = conn.getOutputStream()) {
            out.write(bytes);
        }
    }

    private static String optStr(JSONObject o, String key) {
        if (!o.has(key) || o.isNull(key)) return null;
        String s = o.optString(key, "").trim();
        return s.isEmpty() ? null : s;
    }

    private static String enc(String s) throws IOException {
        return URLEncoder.encode(s, StandardCharsets.UTF_8.name());
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toString(StandardCharsets.UTF_8.name());
    }
}
