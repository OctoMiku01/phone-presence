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
import java.nio.charset.StandardCharsets;

/**
 * Manages Discord headless sessions (POST /users/@me/headless-sessions) so phone-presence can
 * publish Music (type 2) and Video (type 3) Rich Presence independently of the com.discord app
 * running in the background. Each headless session carries one activity and expires after ~20 min.
 */
final class DiscordHeadless {
    private static final String BASE = "https://discord.com/api/v10/users/@me/headless-sessions";
    static final long REFRESH_MS = 8 * 60_000L;

    private final Settings settings;
    private String musicToken;
    private long musicUpdatedAt;
    private String watchToken;
    private long watchUpdatedAt;

    DiscordHeadless(Settings settings) {
        this.settings = settings;
    }

    boolean needsMusicRefresh() {
        return musicToken != null && System.currentTimeMillis() - musicUpdatedAt >= REFRESH_MS;
    }

    boolean needsWatchRefresh() {
        return watchToken != null && System.currentTimeMillis() - watchUpdatedAt >= REFRESH_MS;
    }

    synchronized void setMusic(JSONObject activity) throws IOException {
        if (activity == null) {
            clearMusic();
            return;
        }
        String next = sendWithFallback(activity, musicToken);
        musicToken = next;
        musicUpdatedAt = System.currentTimeMillis();
    }

    synchronized void setWatch(JSONObject activity) throws IOException {
        if (activity == null) {
            clearWatch();
            return;
        }
        String next = sendWithFallback(activity, watchToken);
        watchToken = next;
        watchUpdatedAt = System.currentTimeMillis();
    }

    synchronized void clearMusic() {
        if (musicToken == null) return;
        String t = musicToken;
        musicToken = null;
        musicUpdatedAt = 0;
        deleteQuietly(t);
    }

    synchronized void clearWatch() {
        if (watchToken == null) return;
        String t = watchToken;
        watchToken = null;
        watchUpdatedAt = 0;
        deleteQuietly(t);
    }

    synchronized void clearAll() {
        clearMusic();
        clearWatch();
    }

    private String sendWithFallback(JSONObject activity, String existingToken) throws IOException {
        String bearer = DiscordOAuth.ensureValidToken(settings);
        try {
            return postSession(bearer, activity, existingToken);
        } catch (IOException firstErr) {
            // Retry with a minimal payload if Discord rejects newer fields or external assets/buttons.
            JSONObject minimal = new JSONObject();
            copyIfPresent(activity, minimal, "name", "type", "application_id", "platform", "details", "state", "timestamps");
            try {
                return postSession(bearer, minimal, existingToken);
            } catch (IOException secondErr) {
                // If an old session token expired server-side, create a fresh session once.
                if (existingToken != null) {
                    return postSession(bearer, minimal, null);
                }
                throw firstErr;
            }
        }
    }

    private String postSession(String bearer, JSONObject activity, String sessionToken) throws IOException {
        try {
            JSONObject body = new JSONObject();
            body.put("activities", new JSONArray().put(activity));
            if (sessionToken != null && !sessionToken.isEmpty()) {
                body.put("token", sessionToken);
            }
            String raw = postJson(BASE, bearer, body);
            JSONObject json = new JSONObject(raw);
            String token = json.optString("token", "");
            if (token.isEmpty()) return sessionToken;
            return token;
        } catch (JSONException e) {
            throw new IOException("Headless session JSON error", e);
        }
    }

    private void deleteQuietly(String sessionToken) {
        try {
            String bearer = DiscordOAuth.ensureValidToken(settings);
            JSONObject body = new JSONObject().put("token", sessionToken);
            postJson(BASE + "/delete", bearer, body);
        } catch (Exception ignored) {
            // Best-effort cleanup on stop/preemption.
        }
    }

    private static void copyIfPresent(JSONObject src, JSONObject dst, String... keys) {
        for (String k : keys) {
            if (src.has(k) && !src.isNull(k)) {
                try { dst.put(k, src.get(k)); } catch (JSONException ignored) {}
            }
        }
    }

    private static String postJson(String address, String bearer, JSONObject body) throws IOException {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(15_000);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(bytes.length);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + bearer);
            conn.setRequestProperty("User-Agent", "phone-presence-discord-fallback");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            int code = conn.getResponseCode();
            if (code == 204) return "";
            InputStream in = code / 100 == 2 ? conn.getInputStream() : conn.getErrorStream();
            String raw = in != null ? read(in) : "";
            if (code / 100 != 2) {
                throw new IOException("Discord headless HTTP " + code + (raw.isEmpty() ? "" : ": " + raw.substring(0, Math.min(120, raw.length()))));
            }
            return raw;
        } finally {
            conn.disconnect();
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toString(StandardCharsets.UTF_8.name());
    }
}
