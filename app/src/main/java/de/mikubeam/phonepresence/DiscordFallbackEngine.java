package de.mikubeam.phonepresence;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fallback engine running inside WatchService (priority 3: primary -> pc -> phone).
 * Independent of Watching-sharing pause/snooze; controlled via Settings discordMode (auto/force/off).
 */
final class DiscordFallbackEngine implements DiscordGateway.Listener {
    private static final long LEADER_CHECK_MS = 30_000L;
    private static final long MUSIC_POLL_MS = 10_000L;
    private static final long WATCH_POLL_MS = 15_000L;
    private static final long SITE_HB_MS = 60_000L;
    private static final long SESSION_GRACE_MS = 3 * 60_000L;

    static volatile boolean active;
    static volatile String leader;
    static volatile String statusSummary = "Off";
    static volatile String lastError;
    static volatile String currentTrackText;
    static volatile String currentVideoText;
    static volatile String currentGamesText;

    private static volatile DiscordFallbackEngine instance;

    static void poke() {
        DiscordFallbackEngine e = instance;
        if (e != null) e.pokeInternal();
    }

    private final Settings settings;
    private final DiscordHeadless headless;
    private final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Map<String, Long[]> gameSessions = new HashMap<>(); // [startMs, goneSinceMs]

    private DiscordGateway gateway;
    private String activeBotToken = "";
    private String activeUserId = "";
    private boolean leaseClaimed;
    private long nextLeaderCheck;
    private long nextMusicPoll;
    private long nextWatchPoll;
    private long nextSiteHb;
    private String sentMusicJson = "null";
    private String sentWatchJson = "null";
    private long lastWatchStartMs;
    private long lastWatchEndMs;
    private volatile boolean spotifyActive;
    private String discordStatus = "offline";
    private List<DiscordSite.GameInfo> currentGames = new ArrayList<>();
    private String pushedPresenceJson;
    private String leaderError;
    private String musicError;
    private String watchError;
    private String gatewayError;
    private String gamesError;

    DiscordFallbackEngine(Settings settings) {
        this.settings = settings;
        this.headless = new DiscordHeadless(settings);
    }

    void start() {
        if (!running.compareAndSet(false, true)) return;
        instance = this;
        exec.scheduleWithFixedDelay(this::tickSafe, 2, 5, TimeUnit.SECONDS);
    }

    void stop() {
        if (!running.compareAndSet(true, false)) return;
        instance = null;
        exec.execute(() -> {
            teardownActive();
            if (leaseClaimed && !settings.token().isEmpty()) {
                leaseClaimed = false;
                try { DiscordSite.reportLeader(settings.url(), settings.token(), "phone", false); }
                catch (Exception ignored) {}
            }
            active = false;
            statusSummary = "Off";
        });
        exec.shutdown();
    }

    private void pokeInternal() {
        nextLeaderCheck = 0;
        nextMusicPoll = 0;
        nextWatchPoll = 0;
        if (!exec.isShutdown()) exec.execute(this::tickSafe);
    }

    private void tickSafe() {
        if (!running.get()) return;
        try {
            tick();
        } catch (Exception e) {
            lastError = e.getMessage();
        }
    }

    private void tick() {
        long now = System.currentTimeMillis();
        String mode = settings.discordMode();
        String siteUrl = settings.url();
        String siteToken = settings.token();
        boolean configured = !siteToken.isEmpty() && settings.discordAnyConfigured();

        boolean shouldRun = false;
        if ("off".equals(mode) || !configured) {
            if (leaseClaimed && !siteToken.isEmpty()) {
                leaseClaimed = false;
                try { DiscordSite.reportLeader(siteUrl, siteToken, "phone", false); } catch (Exception ignored) {}
            }
            leader = null;
            leaderError = null;
            musicError = null;
            watchError = null;
            gatewayError = null;
            gamesError = null;
            syncError();
            statusSummary = "off".equals(mode) ? "Off" : "Not configured";
        } else if ("force".equals(mode)) {
            shouldRun = true;
            statusSummary = "Forced on";
            if (now >= nextLeaderCheck) {
                nextLeaderCheck = now + LEADER_CHECK_MS;
                try {
                    DiscordSite.LeaderResult res = DiscordSite.reportLeader(siteUrl, siteToken, "phone", true);
                    leaseClaimed = true;
                    leader = res.leader;
                    leaderError = null;
                } catch (Exception e) {
                    leaderError = e.getMessage();
                }
                syncError();
            }
        } else { // auto
            if (now >= nextLeaderCheck) {
                nextLeaderCheck = now + LEADER_CHECK_MS;
                try {
                    DiscordSite.LeaderResult res = DiscordSite.reportLeader(siteUrl, siteToken, "phone", true);
                    leaseClaimed = true;
                    leader = res.leader;
                    shouldRun = res.supported && res.isLeader;
                    leaderError = res.supported ? null : "Website missing /api/discord-leader";
                } catch (Exception e) {
                    leaderError = e.getMessage();
                    shouldRun = false;
                }
                syncError();
            } else {
                shouldRun = active;
            }
            if (shouldRun) statusSummary = "Fallback active";
            else if ("primary".equals(leader)) statusSummary = "Standby (discord-presence active)";
            else if ("pc".equals(leader)) statusSummary = "Standby (pc-presence active)";
            else statusSummary = lastError != null ? "Error: " + lastError : "Standby";
        }

        if (shouldRun != active) {
            active = shouldRun;
            if (!active) teardownActive();
        }

        if (!active) return;

        reconcileGateway();

        if (settings.discordMusicEnabled() && settings.discordMusicConfigured()) {
            if (now >= nextMusicPoll || headless.needsMusicRefresh()) {
                nextMusicPoll = now + MUSIC_POLL_MS;
                updateMusic(siteUrl, siteToken);
            }
        } else if (!"null".equals(sentMusicJson) || currentTrackText != null) {
            sentMusicJson = "null";
            currentTrackText = null;
            musicError = null;
            syncError();
            headless.clearMusic();
        }

        if (settings.discordWatchingEnabled() && settings.discordWatchingConfigured()) {
            if (now >= nextWatchPoll || headless.needsWatchRefresh()) {
                nextWatchPoll = now + WATCH_POLL_MS;
                updateWatching(siteUrl, siteToken);
            }
        } else if (!"null".equals(sentWatchJson) || currentVideoText != null) {
            sentWatchJson = "null";
            currentVideoText = null;
            watchError = null;
            syncError();
            lastWatchStartMs = 0;
            lastWatchEndMs = 0;
            headless.clearWatch();
        }

        if (settings.discordGamesEnabled() && settings.discordGamesConfigured()) {
            if (gateway != null && gateway.isReady() && now >= nextSiteHb) {
                nextSiteHb = now + SITE_HB_MS;
                pushGames(siteUrl, siteToken, discordStatus, currentGames, false);
            }
        } else if (pushedPresenceJson != null) {
            pushedPresenceJson = null;
            pushGames(siteUrl, siteToken, "offline", new ArrayList<>(), true);
        }
    }

    private void teardownActive() {
        headless.clearAll();
        sentMusicJson = "null";
        sentWatchJson = "null";
        currentTrackText = null;
        currentVideoText = null;
        currentGamesText = null;
        musicError = null;
        watchError = null;
        gatewayError = null;
        gamesError = null;
        syncError();
        lastWatchStartMs = 0;
        lastWatchEndMs = 0;
        if (gateway != null) {
            gateway.stop();
            gateway = null;
        }
        activeBotToken = "";
        activeUserId = "";
        if (pushedPresenceJson != null && !settings.token().isEmpty()) {
            pushedPresenceJson = null;
            pushGames(settings.url(), settings.token(), "offline", new ArrayList<>(), true);
        }
    }

    private void reconcileGateway() {
        boolean wantBot = settings.discordGamesConfigured()
                && (settings.discordGamesEnabled() || (settings.discordMusicEnabled() && settings.discordSpotifyStepAside()));
        String desiredBot = wantBot ? settings.discordBotToken() : "";
        String desiredUser = wantBot ? settings.discordUserId() : "";
        if (desiredBot.equals(activeBotToken) && desiredUser.equals(activeUserId)) return;
        if (gateway != null) {
            gateway.stop();
            gateway = null;
        }
        activeBotToken = desiredBot;
        activeUserId = desiredUser;
        spotifyActive = false;
        if (wantBot) {
            gateway = new DiscordGateway(desiredBot, desiredUser, this);
            gateway.start();
            nextSiteHb = System.currentTimeMillis() + SITE_HB_MS;
        } else {
            discordStatus = "offline";
            currentGames = new ArrayList<>();
            currentGamesText = null;
        }
    }

    private void updateMusic(String siteUrl, String siteToken) {
        try {
            DiscordSite.TrackInfo t = DiscordSite.fetchNowPlaying(siteUrl, siteToken);
            currentTrackText = t != null ? t.artist + " – " + t.name : null;
            boolean suppress = settings.discordSpotifyStepAside() && spotifyActive;
            String appId = settings.discordOAuthClientId();
            if (appId.isEmpty()) appId = settings.discordClientId();
            JSONObject act = (t != null && !suppress) ? buildMusicActivity(t, appId) : null;
            String json = act == null ? "null" : act.toString();
            if (!json.equals(sentMusicJson) || headless.needsMusicRefresh()) {
                headless.setMusic(act);
                sentMusicJson = json;
            }
            musicError = null;
        } catch (Exception e) {
            musicError = "Music: " + e.getMessage();
        }
        syncError();
    }

    private void updateWatching(String siteUrl, String siteToken) {
        try {
            DiscordSite.VideoInfo v = DiscordSite.fetchNowWatching(siteUrl, siteToken);
            currentVideoText = v != null ? v.title : null;
            // Headless sessions must use the application_id that issued the OAuth2 token;
            // using a separate Watching Client ID triggers HTTP 400 (code 50001 Missing Access).
            String appId = settings.discordOAuthClientId();
            if (appId.isEmpty()) appId = settings.discordWatchingClientId();
            JSONObject act = v != null ? buildWatchingActivity(v, appId) : null;
            String json = act == null ? "null" : act.toString();
            if (!json.equals(sentWatchJson) || headless.needsWatchRefresh()) {
                headless.setWatch(act);
                sentWatchJson = json;
            }
            watchError = null;
        } catch (Exception e) {
            watchError = "Video: " + e.getMessage();
        }
        syncError();
    }

    private JSONObject buildMusicActivity(DiscordSite.TrackInfo t, String appId) throws JSONException {
        long now = System.currentTimeMillis();
        JSONObject ts = new JSONObject().put("start", t.effectiveStartMs);
        if (t.durationMs > 0) {
            long end = t.effectiveStartMs + t.durationMs;
            if (now < end) ts.put("end", end);
        }
        JSONObject obj = new JSONObject()
                .put("name", field(t.artist) != null ? field(t.artist) : "Music")
                .put("type", 2)
                .put("application_id", appId)
                .put("platform", "android")
                .put("status_display_type", 2)
                .put("details", field(t.name))
                .put("state", field(t.artist))
                .put("timestamps", ts);
        if (t.url != null && t.url.length() <= 256) obj.put("details_url", t.url);
        try {
            String artistUrl = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(t.artist, StandardCharsets.UTF_8.name());
            if (artistUrl.length() <= 256) obj.put("state_url", artistUrl);
        } catch (Exception ignored) {}
        if (t.cover != null && t.cover.length() <= 256) {
            JSONObject assets = new JSONObject().put("large_image", t.cover);
            if (t.album != null && !t.album.equalsIgnoreCase(t.name)) {
                String af = field(t.album);
                if (af != null) assets.put("large_text", af);
            }
            obj.put("assets", assets);
        }
        if (t.url != null && t.url.length() <= 512) {
            String label = t.url.startsWith("https://music.youtube.com/") ? "Listen on YouTube Music" : "Listen on YouTube";
            obj.put("buttons", new JSONArray().put(new JSONObject().put("label", label).put("url", t.url)));
        }
        return obj;
    }

    private JSONObject buildWatchingActivity(DiscordSite.VideoInfo v, String appId) throws JSONException {
        long now = System.currentTimeMillis();
        long since = (v.startMs > 0 && v.startMs <= now + 60_000L) ? Math.min(v.startMs, now) : now;
        JSONObject ts = null;
        if (!v.paused) {
            if (v.positionMs >= 0 && v.durationMs > 0) {
                long start = now - v.positionMs;
                if (lastWatchStartMs > 0 && Math.abs(lastWatchStartMs - start) < 3_000L && (lastWatchEndMs - lastWatchStartMs) == v.durationMs) {
                    ts = new JSONObject().put("start", lastWatchStartMs).put("end", lastWatchEndMs);
                } else {
                    lastWatchStartMs = start;
                    lastWatchEndMs = start + v.durationMs;
                    ts = new JSONObject().put("start", start).put("end", lastWatchEndMs);
                }
            } else {
                lastWatchStartMs = 0;
                lastWatchEndMs = 0;
                ts = new JSONObject().put("start", since);
            }
        } else {
            lastWatchStartMs = 0;
            lastWatchEndMs = 0;
        }
        String stateText = v.paused
                ? ("Paused" + (v.channel != null ? " · " + v.channel : ""))
                : v.channel;
        JSONObject obj = new JSONObject()
                .put("name", "MikuVideo")
                .put("type", 3)
                .put("application_id", appId)
                .put("platform", "android")
                .put("status_display_type", 2)
                .put("details", field(v.title));
        String sf = field(stateText);
        if (sf != null) obj.put("state", sf);
        if (ts != null) obj.put("timestamps", ts);
        JSONObject assets = new JSONObject();
        if (v.thumb != null && v.thumb.length() <= 256) assets.put("large_image", v.thumb);
        if (appId.equals(settings.discordWatchingClientId()) && ("pc".equals(v.device) || "phone".equals(v.device))) {
            assets.put("small_image", v.device);
            assets.put("small_text", "phone".equals(v.device) ? "Phone" : "PC");
        }
        if (assets.length() > 0) obj.put("assets", assets);
        return obj;
    }

    @Override
    public void onPresence(String status, List<DiscordGateway.RawActivity> activities) {
        if (exec.isShutdown()) return;
        exec.execute(() -> {
            boolean wasSpotify = spotifyActive;
            boolean nowSpotify = false;
            List<DiscordGateway.RawActivity> rawGames = new ArrayList<>();
            String musicId = settings.discordClientId();
            for (DiscordGateway.RawActivity a : activities) {
                if (a.type == 2 && "Spotify".equals(a.name)) nowSpotify = true;
                if (a.type == 0 && a.name != null && !a.name.trim().isEmpty() && !musicId.equals(a.appId)) {
                    rawGames.add(a);
                }
            }
            spotifyActive = nowSpotify;
            if (wasSpotify != nowSpotify && settings.discordSpotifyStepAside() && settings.discordMusicEnabled()) {
                nextMusicPoll = 0;
            }
            long nowMs = System.currentTimeMillis();
            Set<String> playingNames = new HashSet<>();
            for (DiscordGateway.RawActivity a : rawGames) playingNames.add(a.name);
            forgetEndedSessions(playingNames, nowMs);

            List<DiscordSite.GameInfo> games = new ArrayList<>();
            List<String> names = new ArrayList<>();
            for (DiscordGateway.RawActivity a : rawGames) {
                long start = sessionStart(a.name, a.timestampStartMs > 0 ? a.timestampStartMs : (a.createdAtMs > 0 ? a.createdAtMs : nowMs));
                String icon = a.appId != null ? DiscordSite.fetchDiscordAppIcon(a.appId) : null;
                if (icon == null && a.largeImage != null) {
                    if (a.largeImage.startsWith("mp:")) icon = "https://media.discordapp.net/" + a.largeImage.substring(3);
                    else if (a.appId != null && a.largeImage.matches("\\d+")) {
                        icon = "https://cdn.discordapp.com/app-assets/" + a.appId + "/" + a.largeImage + ".png?size=128";
                    }
                }
                games.add(new DiscordSite.GameInfo(a.name, a.details, a.state, start, icon));
                names.add(a.name);
            }
            discordStatus = status;
            currentGames = games;
            currentGamesText = names.isEmpty() ? null : String.join(", ", names);

            if (active && settings.discordGamesEnabled() && settings.discordGamesConfigured()) {
                String sig = serialize(status, games);
                if (!sig.equals(pushedPresenceJson)) {
                    pushGames(settings.url(), settings.token(), status, games, false);
                }
            }
        });
    }

    @Override
    public void onStateChanged() {
        String err = gateway != null ? gateway.getLastError() : null;
        gatewayError = (err != null && !err.isEmpty()) ? "Gateway: " + err : null;
        syncError();
    }

    private void syncError() {
        List<String> parts = new ArrayList<>();
        if (leaderError != null && !leaderError.isEmpty()) parts.add(leaderError);
        if (musicError != null && !musicError.isEmpty()) parts.add(musicError);
        if (watchError != null && !watchError.isEmpty()) parts.add(watchError);
        if (gatewayError != null && !gatewayError.isEmpty()) parts.add(gatewayError);
        if (gamesError != null && !gamesError.isEmpty()) parts.add(gamesError);
        lastError = parts.isEmpty() ? null : String.join(" · ", parts);
    }

    private void pushGames(String siteUrl, String siteToken, String status, List<DiscordSite.GameInfo> games, boolean isClear) {
        try {
            DiscordSite.pushPresence(siteUrl, siteToken, status, games);
            if (!isClear) pushedPresenceJson = serialize(status, games);
            gamesError = null;
        } catch (Exception e) {
            gamesError = "Games: " + e.getMessage();
        }
        syncError();
    }

    private long sessionStart(String name, long reported) {
        Long[] s = gameSessions.get(name);
        if (s == null) {
            gameSessions.put(name, new Long[]{reported, 0L});
            return reported;
        }
        s[0] = Math.min(s[0], reported);
        s[1] = 0L;
        return s[0];
    }

    private void forgetEndedSessions(Set<String> playing, long nowMs) {
        Iterator<Map.Entry<String, Long[]>> it = gameSessions.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long[]> e = it.next();
            Long[] s = e.getValue();
            if (s[1] > 0 && nowMs - s[1] > SESSION_GRACE_MS) it.remove();
            else if (!playing.contains(e.getKey()) && s[1] == 0) s[1] = nowMs;
        }
    }

    private static String serialize(String status, List<DiscordSite.GameInfo> games) {
        StringBuilder sb = new StringBuilder(status).append('|');
        for (DiscordSite.GameInfo g : games) {
            sb.append(g.name).append(':').append(g.details).append(':').append(g.state).append(':').append(g.startMs).append(';');
        }
        return sb.toString();
    }

    private static String field(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty()) return null;
        if (t.length() < 2) return t + " ";
        return t.length() > 128 ? t.substring(0, 127) + "…" : t;
    }
}
