package de.mikubeam.phonepresence;

import android.net.Uri;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * Discord OAuth2 + PKCE helper for headless sessions (scope: identify sdk.social_layer_presence).
 * Uses redirect URI phonepresence://discord-auth (no client secret stored on device).
 */
final class DiscordOAuth {
    static final String REDIRECT_URI = "phonepresence://discord-auth";
    private static final String TOKEN_URL = "https://discord.com/api/v10/oauth2/token";
    private static final String SCOPE = "identify sdk.social_layer_presence";
    private static final SecureRandom RNG = new SecureRandom();

    private DiscordOAuth() {}

    /** Builds the authorize URL and saves the PKCE verifier/state in Settings. */
    static String startAuth(Settings settings, String clientId) throws IOException {
        byte[] verifierBytes = new byte[48];
        RNG.nextBytes(verifierBytes);
        String verifier = base64Url(verifierBytes);

        byte[] stateBytes = new byte[16];
        RNG.nextBytes(stateBytes);
        String state = base64Url(stateBytes);

        String challenge;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            challenge = base64Url(md.digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception e) {
            throw new IOException("SHA-256 unavailable", e);
        }

        settings.setDiscordPkce(verifier, state, clientId.trim());
        return Uri.parse("https://discord.com/oauth2/authorize").buildUpon()
                .appendQueryParameter("client_id", clientId.trim())
                .appendQueryParameter("redirect_uri", REDIRECT_URI)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("scope", SCOPE)
                .appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("state", state)
                .build()
                .toString();
    }

    /** Exchanges the authorization code returned to phonepresence://discord-auth. */
    static void exchangeCode(Settings settings, String code, String state) throws IOException {
        String expectedState = settings.discordPkceState();
        String verifier = settings.discordPkceVerifier();
        String clientId = settings.discordOAuthClientId();
        if (expectedState.isEmpty() || verifier.isEmpty() || clientId.isEmpty()) {
            throw new IOException("No pending Discord login");
        }
        if (!expectedState.equals(state)) {
            throw new IOException("OAuth state mismatch");
        }
        String form = "grant_type=authorization_code"
                + "&client_id=" + enc(clientId)
                + "&code=" + enc(code)
                + "&redirect_uri=" + enc(REDIRECT_URI)
                + "&code_verifier=" + enc(verifier);
        JSONObject json = postForm(TOKEN_URL, form);
        saveTokens(settings, clientId, json);
    }

    /** Returns a valid access token, refreshing automatically when near expiry. */
    static synchronized String ensureValidToken(Settings settings) throws IOException {
        String access = settings.discordAccessToken();
        long expiresAt = settings.discordTokenExpiresAt();
        if (!access.isEmpty() && expiresAt > System.currentTimeMillis() + 120_000L) {
            return access;
        }
        String refresh = settings.discordRefreshToken();
        String clientId = settings.discordOAuthClientId();
        if (refresh.isEmpty() || clientId.isEmpty()) {
            throw new IOException("Discord OAuth2 not connected");
        }
        String form = "grant_type=refresh_token"
                + "&client_id=" + enc(clientId)
                + "&refresh_token=" + enc(refresh);
        JSONObject json = postForm(TOKEN_URL, form);
        saveTokens(settings, clientId, json);
        return settings.discordAccessToken();
    }

    private static void saveTokens(Settings settings, String clientId, JSONObject json) throws IOException {
        String access = json.optString("access_token", "");
        if (access.isEmpty()) throw new IOException("Discord returned no access token");
        String refresh = json.optString("refresh_token", settings.discordRefreshToken());
        long expiresInSec = json.optLong("expires_in", 604_800L);
        long expiresAt = System.currentTimeMillis() + Math.max(60L, expiresInSec) * 1000L;
        settings.setDiscordOAuthTokens(clientId, access, refresh, expiresAt);
    }

    private static JSONObject postForm(String address, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(15_000);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(bytes.length);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            conn.setRequestProperty("User-Agent", "phone-presence-discord-fallback");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            int code = conn.getResponseCode();
            InputStream in = code / 100 == 2 ? conn.getInputStream() : conn.getErrorStream();
            String raw = in != null ? read(in) : "";
            if (code / 100 != 2) {
                throw new IOException("Discord OAuth HTTP " + code + (raw.isEmpty() ? "" : ": " + raw.substring(0, Math.min(120, raw.length()))));
            }
            return new JSONObject(raw);
        } catch (org.json.JSONException e) {
            throw new IOException("Unreadable Discord OAuth response", e);
        } finally {
            conn.disconnect();
        }
    }

    private static String base64Url(byte[] bytes) {
        return Base64.encodeToString(bytes, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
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
