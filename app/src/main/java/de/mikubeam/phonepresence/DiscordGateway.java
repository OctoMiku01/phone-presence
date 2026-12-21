package de.mikubeam.phonepresence;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Minimal pure-Java RFC 6455 WebSocket client for Discord's Bot Gateway (no extra dependencies).
 * Observes one user's presence (status, games, Spotify) via GUILDS | GUILD_PRESENCES.
 */
final class DiscordGateway {
    private static final String HOST = "gateway.discord.gg";
    private static final int PORT = 443;
    private static final String PATH = "/?v=10&encoding=json";
    private static final int INTENTS = (1 << 0) | (1 << 8); // GUILDS | GUILD_PRESENCES

    private static final int OP_DISPATCH = 0;
    private static final int OP_HEARTBEAT = 1;
    private static final int OP_IDENTIFY = 2;
    private static final int OP_RECONNECT = 7;
    private static final int OP_INVALID_SESSION = 9;
    private static final int OP_HELLO = 10;
    private static final int OP_HEARTBEAT_ACK = 11;

    interface Listener {
        void onPresence(String status, List<RawActivity> activities);
        void onStateChanged();
    }

    static final class RawActivity {
        final int type;
        final String name, appId, details, state, largeImage;
        final long timestampStartMs, createdAtMs;

        RawActivity(int type, String name, String appId, String details, String state,
                    long timestampStartMs, long createdAtMs, String largeImage) {
            this.type = type;
            this.name = name;
            this.appId = appId;
            this.details = details;
            this.state = state;
            this.timestampStartMs = timestampStartMs;
            this.createdAtMs = createdAtMs;
            this.largeImage = largeImage;
        }
    }

    private final String token;
    private final String userId;
    private final Listener listener;
    private final SecureRandom rng = new SecureRandom();
    private final Object sendLock = new Object();
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    private volatile boolean ready;
    private volatile String botUsername;
    private volatile String lastError;
    private volatile SSLSocket socket;
    private volatile OutputStream out;
    private volatile Integer seq;
    private volatile boolean acked = true;
    private Thread loopThread;

    DiscordGateway(String token, String userId, Listener listener) {
        this.token = token;
        this.userId = userId;
        this.listener = listener;
    }

    boolean isReady() { return ready; }
    String getBotUsername() { return botUsername; }
    String getLastError() { return lastError; }

    void start() {
        if (loopThread != null) return;
        stopped.set(false);
        loopThread = new Thread(this::runLoop, "discord-gateway");
        loopThread.setDaemon(true);
        loopThread.start();
    }

    void stop() {
        stopped.set(true);
        ready = false;
        closeSocket();
        if (loopThread != null) {
            loopThread.interrupt();
            loopThread = null;
        }
        listener.onStateChanged();
    }

    private void runLoop() {
        long retryMs = 5_000L;
        while (!stopped.get()) {
            Thread hbThread = null;
            boolean fatal = false;
            boolean wasReady = false;
            try {
                SSLSocket sock = connectWs();
                socket = sock;
                InputStream in = new BufferedInputStream(sock.getInputStream());
                out = sock.getOutputStream();

                ByteArrayOutputStream fragBuf = new ByteArrayOutputStream();
                while (!stopped.get()) {
                    Frame f = readFrame(in);
                    if (f == null) break;
                    if (f.opcode == 8) { // Close
                        int code = f.payload.length >= 2 ? ((f.payload[0] & 0xFF) << 8) | (f.payload[1] & 0xFF) : 0;
                        if (code == 4004 || code == 4010 || code == 4011 || code == 4012 || code == 4013 || code == 4014) {
                            lastError = fatalReason(code);
                            fatal = true;
                        } else {
                            lastError = "Disconnected (" + code + ")";
                        }
                        break;
                    }
                    if (f.opcode == 9) { // Ping -> Pong
                        sendFrame(10, f.payload);
                        continue;
                    }
                    if (f.opcode == 10) continue; // Pong
                    if (f.opcode == 1 || f.opcode == 0) {
                        if (f.opcode == 1) fragBuf.reset();
                        fragBuf.write(f.payload);
                        if (!f.fin) continue;
                        String raw = fragBuf.toString(StandardCharsets.UTF_8.name());
                        fragBuf.reset();
                        hbThread = handleMessage(raw, hbThread);
                    }
                }
                wasReady = ready;
            } catch (Exception e) {
                if (!stopped.get()) lastError = e.getMessage();
            } finally {
                ready = false;
                if (hbThread != null) hbThread.interrupt();
                closeSocket();
                listener.onStateChanged();
            }
            if (fatal || stopped.get()) break;
            if (wasReady) retryMs = 5_000L;
            try {
                Thread.sleep(retryMs);
            } catch (InterruptedException e) {
                break;
            }
            retryMs = Math.min(retryMs * 2, 300_000L);
        }
    }

    private Thread handleMessage(String raw, Thread hbThread) throws IOException, JSONException {
        JSONObject msg = new JSONObject(raw);
        if (msg.has("s") && !msg.isNull("s")) seq = msg.optInt("s");
        int op = msg.optInt("op", -1);
        switch (op) {
            case OP_HELLO: {
                long intervalMs = msg.getJSONObject("d").optLong("heartbeat_interval", 45_000L);
                acked = true;
                if (hbThread != null) hbThread.interrupt();
                hbThread = startHeartbeat(intervalMs);
                JSONObject identify = new JSONObject()
                        .put("token", token)
                        .put("intents", INTENTS)
                        .put("properties", new JSONObject()
                                .put("os", "android")
                                .put("browser", "phone-presence")
                                .put("device", "phone-presence"));
                sendGateway(OP_IDENTIFY, identify);
                break;
            }
            case OP_HEARTBEAT:
                sendGateway(OP_HEARTBEAT, seq == null ? JSONObject.NULL : seq);
                break;
            case OP_HEARTBEAT_ACK:
                acked = true;
                break;
            case OP_RECONNECT:
            case OP_INVALID_SESSION:
                closeSocket();
                break;
            case OP_DISPATCH: {
                String type = msg.optString("t", "");
                JSONObject d = msg.optJSONObject("d");
                if (d != null) handleDispatch(type, d);
                break;
            }
        }
        return hbThread;
    }

    private Thread startHeartbeat(long intervalMs) {
        final SSLSocket sock = socket;
        Thread t = new Thread(() -> {
            try {
                long jitter = (long) (new Random().nextDouble() * Math.max(1L, intervalMs));
                Thread.sleep(jitter);
                while (!stopped.get() && socket == sock) {
                    if (!acked) {
                        closeSocket();
                        break;
                    }
                    acked = false;
                    sendGateway(OP_HEARTBEAT, seq == null ? JSONObject.NULL : seq);
                    Thread.sleep(intervalMs);
                }
            } catch (Exception ignored) {}
        }, "discord-gw-hb");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private void handleDispatch(String type, JSONObject d) {
        if ("READY".equals(type)) {
            JSONObject user = d.optJSONObject("user");
            botUsername = user != null ? user.optString("username", "?") : "?";
            JSONArray guilds = d.optJSONArray("guilds");
            ready = true;
            lastError = (guilds == null || guilds.length() == 0) ? "Bot is in no server" : null;
            listener.onStateChanged();
            listener.onPresence("offline", new ArrayList<>());
        } else if ("GUILD_CREATE".equals(type)) {
            JSONArray presences = d.optJSONArray("presences");
            if (presences != null) {
                for (int i = 0; i < presences.length(); i++) {
                    JSONObject p = presences.optJSONObject(i);
                    if (p == null) continue;
                    JSONObject u = p.optJSONObject("user");
                    if (u != null && userId.equals(u.optString("id"))) {
                        dispatchPresence(p);
                        break;
                    }
                }
            }
        } else if ("PRESENCE_UPDATE".equals(type)) {
            JSONObject u = d.optJSONObject("user");
            if (u != null && userId.equals(u.optString("id"))) {
                dispatchPresence(d);
            }
        }
    }

    private void dispatchPresence(JSONObject p) {
        String status = p.optString("status", "offline");
        List<RawActivity> list = new ArrayList<>();
        JSONArray arr = p.optJSONArray("activities");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject a = arr.optJSONObject(i);
                if (a == null) continue;
                int type = a.optInt("type", -1);
                String name = a.optString("name", "");
                String appId = a.isNull("application_id") ? null : a.optString("application_id", null);
                String details = a.isNull("details") ? null : a.optString("details", null);
                String state = a.isNull("state") ? null : a.optString("state", null);
                JSONObject ts = a.optJSONObject("timestamps");
                long start = ts != null ? ts.optLong("start", 0) : 0;
                long created = a.optLong("created_at", 0);
                JSONObject assets = a.optJSONObject("assets");
                String largeImg = (assets != null && !assets.isNull("large_image")) ? assets.optString("large_image", null) : null;
                list.add(new RawActivity(type, name, appId, details, state, start, created, largeImg));
            }
        }
        listener.onPresence(status, list);
    }

    private void sendGateway(int op, Object d) throws IOException {
        try {
            String json = new JSONObject().put("op", op).put("d", d).toString();
            sendFrame(1, json.getBytes(StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private SSLSocket connectWs() throws IOException {
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket sock = (SSLSocket) factory.createSocket(HOST, PORT);
        sock.setSoTimeout(90_000);
        SSLParameters params = sock.getSSLParameters();
        params.setServerNames(List.of(new SNIHostName(HOST)));
        sock.setSSLParameters(params);
        sock.startHandshake();

        byte[] keyBytes = new byte[16];
        rng.nextBytes(keyBytes);
        String wsKey = Base64.getEncoder().encodeToString(keyBytes);
        String req = "GET " + PATH + " HTTP/1.1\r\n"
                + "Host: " + HOST + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "User-Agent: phone-presence-discord-fallback\r\n\r\n";
        OutputStream o = sock.getOutputStream();
        o.write(req.getBytes(StandardCharsets.US_ASCII));
        o.flush();

        InputStream in = sock.getInputStream();
        StringBuilder hdr = new StringBuilder();
        int curr;
        while ((curr = in.read()) != -1) {
            hdr.append((char) curr);
            if (hdr.length() > 8192) throw new IOException("Handshake header too large");
            if (hdr.length() >= 4 && hdr.substring(hdr.length() - 4).equals("\r\n\r\n")) break;
        }
        String firstLine = hdr.toString().split("\r\n")[0];
        if (!firstLine.contains("101")) throw new IOException("Gateway upgrade failed: " + firstLine);
        return sock;
    }

    private static final class Frame {
        final boolean fin;
        final int opcode;
        final byte[] payload;
        Frame(boolean fin, int opcode, byte[] payload) {
            this.fin = fin;
            this.opcode = opcode;
            this.payload = payload;
        }
    }

    private Frame readFrame(InputStream in) throws IOException {
        int b1 = in.read();
        if (b1 < 0) return null;
        int b2 = in.read();
        if (b2 < 0) return null;
        boolean fin = (b1 & 0x80) != 0;
        int opcode = b1 & 0x0F;
        boolean masked = (b2 & 0x80) != 0;
        long len = b2 & 0x7F;
        if (len == 126) {
            byte[] ext = readExact(in, 2);
            len = ((ext[0] & 0xFF) << 8) | (ext[1] & 0xFF);
        } else if (len == 127) {
            byte[] ext = readExact(in, 8);
            len = 0;
            for (int i = 0; i < 8; i++) len = (len << 8) | (ext[i] & 0xFF);
        }
        if (len < 0 || len > 4 * 1024 * 1024) throw new IOException("WebSocket frame too large");
        byte[] mask = masked ? readExact(in, 4) : null;
        byte[] payload = readExact(in, (int) len);
        if (mask != null) {
            for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
        }
        return new Frame(fin, opcode, payload);
    }

    private void sendFrame(int opcode, byte[] payload) throws IOException {
        OutputStream o = out;
        if (o == null) return;
        byte[] mask = new byte[4];
        rng.nextBytes(mask);
        synchronized (sendLock) {
            o.write(0x80 | (opcode & 0x0F));
            int len = payload.length;
            if (len <= 125) {
                o.write(0x80 | len);
            } else if (len <= 65535) {
                o.write(0x80 | 126);
                o.write((len >> 8) & 0xFF);
                o.write(len & 0xFF);
            } else {
                o.write(0x80 | 127);
                for (int i = 7; i >= 0; i--) o.write((len >>> (i * 8)) & 0xFF);
            }
            o.write(mask);
            byte[] masked = new byte[len];
            for (int i = 0; i < len; i++) masked[i] = (byte) (payload[i] ^ mask[i & 3]);
            o.write(masked);
            o.flush();
        }
    }

    private static byte[] readExact(InputStream in, int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) throw new EOFException("Unexpected EOF");
            off += r;
        }
        return buf;
    }

    private void closeSocket() {
        SSLSocket s = socket;
        socket = null;
        out = null;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) {}
        }
    }

    private static String fatalReason(int code) {
        switch (code) {
            case 4004: return "Bot token is wrong";
            case 4014: return "Presence Intent is not enabled";
            default: return "Gateway fatal close (" + code + ")";
        }
    }
}
