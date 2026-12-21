package de.mikubeam.phonepresence;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Requests to the website (POST /api/watching, the same as pc-presence sends) and to GitHub. */
final class Website {
    private Website() {}

    /** Response from POST /api/watching (fields are null when absent on older servers). */
    static final class SendResult {
        final String thumb;
        final boolean hasActiveDevice;
        final String activeDevice;
        final Boolean activePaused;

        SendResult(String thumb, boolean hasActiveDevice, String activeDevice, Boolean activePaused) {
            this.thumb = thumb;
            this.hasActiveDevice = hasActiveDevice;
            this.activeDevice = activeDevice;
            this.activePaused = activePaused;
        }
    }

    /** Currently shown item from GET /api/watching-now. */
    static final class ActiveInfo {
        final String device;
        final String title;
        final boolean paused;

        ActiveInfo(String device, String title, boolean paused) {
            this.device = device;
            this.title = title;
            this.paused = paused;
        }
    }

    /** Sends the video (or null: nothing is watched) and returns thumbnail hash + active device info. */
    static SendResult send(String url, String token, JSONObject item) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("device", "phone");
            body.put("item", item == null ? JSONObject.NULL : item);
        } catch (org.json.JSONException e) {
            throw new IOException(e);
        }
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) new URL(url + "/api/watching").openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(15_000);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(bytes.length);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("User-Agent", "phone-presence");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            int code = conn.getResponseCode();
            if (code == 401) throw new IOException("token not accepted (401)");
            if (code / 100 != 2) throw new IOException("website answered " + code);
            try (InputStream in = conn.getInputStream()) {
                String answer = read(in);
                JSONObject json = new JSONObject(answer);
                String thumbRaw = json.optString("thumb", "");
                String thumb = thumbRaw.isEmpty() || "null".equals(thumbRaw) ? null : thumbRaw;
                boolean hasActive = json.has("activeDevice");
                String activeDevice = null;
                Boolean activePaused = null;
                if (hasActive && !json.isNull("activeDevice")) {
                    String dev = json.optString("activeDevice", "").trim();
                    if (!dev.isEmpty() && !"null".equals(dev)) activeDevice = dev;
                }
                if (json.has("activePaused") && !json.isNull("activePaused")) {
                    activePaused = json.optBoolean("activePaused");
                }
                return new SendResult(thumb, hasActive, activeDevice, activePaused);
            } catch (org.json.JSONException e) {
                return new SendResult(null, false, null, null);
            }
        } finally {
            conn.disconnect();
        }
    }

    /** Checks which device is currently shown on the website (GET /api/watching-now). */
    static ActiveInfo activeNow(String url, String token) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url + "/api/watching-now").openConnection();
        try {
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(10_000);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("User-Agent", "phone-presence");
            int code = conn.getResponseCode();
            if (code / 100 != 2) throw new IOException("Website answered " + code);
            try (InputStream in = conn.getInputStream()) {
                JSONObject root = new JSONObject(read(in));
                JSONObject item = root.optJSONObject("item");
                if (item == null) return null;
                String dev = item.optString("device", "").trim();
                if (dev.isEmpty() || "null".equals(dev)) return null;
                String title = item.optString("title", "").trim();
                if ("null".equals(title)) title = "";
                boolean paused = item.optBoolean("paused", false);
                return new ActiveInfo(dev, title, paused);
            } catch (org.json.JSONException e) {
                return null;
            }
        } finally {
            conn.disconnect();
        }
    }

    /** Checks address and token without changing anything (GET /api/watching-now). Throws with a
     *  readable reason when they don't work. */
    static void test(String url, String token) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url + "/api/watching-now").openConnection();
        try {
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(15_000);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("User-Agent", "phone-presence");
            int code = conn.getResponseCode();
            // The website answers 404 to a wrong token on purpose (it doesn't reveal the address).
            if (code == 401 || code == 404) throw new IOException("Token not accepted");
            if (code / 100 != 2) throw new IOException("Website answered " + code);
        } finally {
            conn.disconnect();
        }
    }

    /** GET of a JSON object (for the update check). */
    static JSONObject getJson(String address) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        try {
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(15_000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "phone-presence");
            int code = conn.getResponseCode();
            if (code / 100 != 2) throw new IOException("Answered " + code);
            try (InputStream in = conn.getInputStream()) {
                return new JSONObject(read(in));
            } catch (org.json.JSONException e) {
                throw new IOException("Unreadable answer");
            }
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
