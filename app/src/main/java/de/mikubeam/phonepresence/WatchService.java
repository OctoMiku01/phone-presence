package de.mikubeam.phonepresence;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Build;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Watches the media sessions of the video apps (YouTube, Netflix, Twitch, ...) and tells the website
 * which video plays and where in it: once it has played 20 s, then every minute, and right away
 * when it is paused, plays again, jumps (seeking) or stops.
 * The same rules as pc-presence on the PC. Android only hands media sessions to an app with
 * notification access, which is why this is a notification listener; it never reads notifications.
 */
public class WatchService extends NotificationListenerService {
    private static final long TICK_MS = 5_000;
    private static final long[] BACKOFF_MS = { 10_000, 30_000, 60_000, 120_000, 300_000 };
    private static final int NOTIFICATION_ID = 1;
    private static final String CHANNEL = "status";

    /** Whether Android has the listener connected right now (KeepAlive binds it again if not). */
    static volatile boolean connected;

    /** What the main screen shows: the followed video, or null. Same process, so no IPC needed. */
    static final class Now {
        String app, title, channel;
        boolean playing;
        boolean reported;     // the website shows it (else it counts after 20 s)
        long firstSeen;       // elapsedRealtime when first seen playing
        long position = -1;   // ms at sampledAt, -1 = unknown
        long duration;
        float speed = 1f;
        long sampledAt;       // elapsedRealtime
        Bitmap thumb;

        /** Where the video is now, counting on from the sample while it plays. */
        long positionNow() {
            if (position < 0) return -1;
            long pos = playing ? position + (long) ((SystemClock.elapsedRealtime() - sampledAt) * speed) : position;
            return duration > 0 ? Math.min(pos, duration) : pos;
        }
    }

    static volatile Now now;
    /** When a playing video is ignored because of a hide rule (and nothing else plays). */
    static volatile String hiddenRule;
    static volatile String hiddenApp;
    /** When another device (e.g. "pc") is currently the active device shown on the website. */
    static volatile String otherDevice;
    static volatile String otherDeviceTitle;
    static volatile boolean otherDevicePaused;
    private static volatile WatchService instance;

    /** Updates tracked other-device state. Null or "phone" clears it. */
    static void updateOtherDevice(String activeDevice, String title, Boolean paused) {
        if (activeDevice == null || activeDevice.isEmpty() || "phone".equalsIgnoreCase(activeDevice)) {
            otherDevice = null;
            otherDeviceTitle = null;
            otherDevicePaused = false;
            return;
        }
        boolean sameDevice = activeDevice.equalsIgnoreCase(otherDevice);
        otherDevice = activeDevice;
        if (title != null) {
            String trimmed = title.trim();
            otherDeviceTitle = trimmed.isEmpty() ? null : trimmed;
        } else if (!sameDevice) {
            otherDeviceTitle = null;
        }
        otherDevicePaused = paused != null && paused;
    }

    /** Looks again right away (after Sharing, settings, or test changed), resetting retry backoff. */
    static void poke() {
        WatchService s = instance;
        if (s != null) {
            s.handler.post(() -> {
                s.failCount = 0;
                s.nextRetryAt = 0;
                s.handler.removeCallbacks(s.tick);
                s.handler.post(s.tick);
            });
        }
    }
    /** The last answer from the website: when it last took an update, and the last error (null = ok). */
    static volatile long lastOkAt;
    static volatile String lastError;

    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Network requests run one after another, off the main thread. */
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private MediaSessionManager sessions;
    private ComponentName me;
    private Settings settings;
    private DiscordFallbackEngine discordFallback;
    private boolean running;

    // The video being followed (main thread only).
    private String key;          // title + channel
    private String title;
    private String channel;
    private long startWall;      // when it started playing (ms since 1970, for the website)
    private long firstSeen;      // elapsedRealtime when first seen playing
    private long lastPlaying;    // elapsedRealtime when last seen playing
    private long lastSeen;       // elapsedRealtime when last seen at all (playing or paused)
    private String thumbHash;    // thumbnail stored on the website
    private boolean thumbTried;
    private boolean reported;    // whether the website shows it
    private long lastSent;
    private boolean sentPlaying;  // what the website was told last: playing or paused,
    private long sentPosition;    // where in the video (-1 = unknown)
    private float sentSpeed;      // and how fast it plays
    private long lastDuration;    // duration of the followed video (0 = unknown), for ad/Short extrapolation
    private int failCount;        // consecutive send errors for backoff
    private long nextRetryAt;     // elapsedRealtime before which failed sends are not retried
    private long scheduledSnoozeEnd;
    private String lastStatus;
    private Media lastMedia;      // what current() found on the last tick (not an ad)
    private Bitmap uiThumb;       // the followed video's picture for the main screen
    private String uiThumbKey;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            try {
                check();
                publish();
            } catch (RuntimeException e) {
                status("Error: " + e.getMessage());
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    private final Runnable snoozeEnd = () -> {
        scheduledSnoozeEnd = 0;
        if (!running) return;
        if (settings.clearExpiredSnooze()) SharingTile.refresh(this);
        handler.removeCallbacks(tick);
        handler.post(tick);
    };

    private final MediaSessionManager.OnActiveSessionsChangedListener changed = controllers -> {
        handler.removeCallbacks(tick);
        handler.post(tick);
    };

    @Override
    public void onListenerConnected() {
        settings = new Settings(this);
        me = new ComponentName(this, WatchService.class);
        sessions = getSystemService(MediaSessionManager.class);
        sessions.addOnActiveSessionsChangedListener(changed, me, handler);
        running = true;
        connected = true;
        instance = this;
        lastStatus = null;
        foreground("Running – nothing playing");
        handler.post(tick);
        status("Running – nothing playing");
        if (discordFallback == null) discordFallback = new DiscordFallbackEngine(settings);
        discordFallback.start();
        KeepAlive.ensure(this);
    }

    @Override
    public void onListenerDisconnected() {
        running = false;
        connected = false;
        instance = null;
        now = null;
        hiddenRule = null;
        hiddenApp = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        // Unbound by the system (not by taking away the access): ask to be bound again.
        KeepAlive.ensure(this);
        handler.removeCallbacks(tick);
        handler.removeCallbacks(snoozeEnd);
        scheduledSnoozeEnd = 0;
        if (sessions != null) sessions.removeOnActiveSessionsChangedListener(changed);
        if (discordFallback != null) { discordFallback.stop(); discordFallback = null; }
        if (reported) send(null);
        forget();
    }

    @Override
    public void onDestroy() {
        running = false;
        connected = false;
        handler.removeCallbacks(tick);
        handler.removeCallbacks(snoozeEnd);
        network.shutdown();
        super.onDestroy();
    }

    /** What one media session plays right now. */
    private static final class Media {
        String app, title, channel;
        boolean playing, isShort;
        MediaMetadata metadata;
        long position = -1;   // ms into the video, -1 = unknown (live stream)
        long duration;        // ms, 0 = unknown
        float speed = 1f;
    }

    /** The playing video of an allowed app, else a paused one, else null. Something shorter than
     *  MIN_LENGTH_MS comes back with isShort (a Short or an ad) when nothing else plays. */
    private Media current() {
        List<MediaController> controllers = sessions.getActiveSessions(me);
        Set<String> apps = settings.apps();
        Media paused = null;
        Media shortOne = null;
        String hitRule = null;
        String hitApp = null;
        for (MediaController c : controllers) {
            settings.addSeen(c.getPackageName());
            if (!apps.contains(c.getPackageName())) continue;
            MediaMetadata md = c.getMetadata();
            if (md == null) continue;
            String t = text(md, MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            if (t.isEmpty()) continue;
            PlaybackState state = c.getPlaybackState();
            int s = state == null ? PlaybackState.STATE_NONE : state.getState();
            Media m = new Media();
            m.app = c.getPackageName();
            m.title = t;
            m.channel = text(md, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            m.playing = s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING;
            m.metadata = md;
            // On the hide list: as if it weren't there (remember rule for status line).
            String rule = settings.hiddenMatch(m.title, m.channel);
            if (rule != null) {
                if (m.playing && hitRule == null) {
                    hitRule = rule;
                    hitApp = m.app;
                }
                continue;
            }
            long length = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
            // Where the video is: the app's last reported position plus the time since, while playing.
            if (length > 0 && state != null && state.getPosition() >= 0) {
                if (state.getPlaybackSpeed() > 0) m.speed = state.getPlaybackSpeed();
                long pos = state.getPosition();
                if (m.playing && state.getLastPositionUpdateTime() > 0) {
                    pos += (long) ((SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime()) * m.speed);
                }
                m.duration = length;
                m.position = Math.max(0, Math.min(pos, length));
            }
            if (length > 0 && length < Settings.MIN_LENGTH_MS) {
                if (m.playing && shortOne == null) { m.isShort = true; shortOne = m; }
                continue;
            }
            if (m.playing) {
                hiddenRule = null;
                hiddenApp = null;
                return m;
            }
            if (paused == null) paused = m;
        }
        if (shortOne != null) {
            hiddenRule = hitRule;
            hiddenApp = hitApp;
            return shortOne;
        }
        if (paused != null) {
            hiddenRule = hitRule;
            hiddenApp = hitApp;
            return paused;
        }
        hiddenRule = hitRule;
        hiddenApp = hitApp;
        return null;
    }

    private static String text(MediaMetadata md, String... keys) {
        for (String k : keys) {
            CharSequence v = md.getText(k);
            if (v != null && v.toString().trim().length() > 0) return v.toString().trim().replaceAll("\\s+", " ");
        }
        return "";
    }

    private void check() {
        if (settings.clearExpiredSnooze()) {
            SharingTile.refresh(this);
        }
        long snoozeUntil = settings.snoozeUntil();
        boolean snoozed = !settings.paused() && snoozeUntil > System.currentTimeMillis();
        if (snoozed) {
            if (scheduledSnoozeEnd != snoozeUntil) {
                handler.removeCallbacks(snoozeEnd);
                scheduledSnoozeEnd = snoozeUntil;
                long delay = Math.max(1_000, snoozeUntil - System.currentTimeMillis() + 250);
                handler.postDelayed(snoozeEnd, delay);
            }
        } else if (scheduledSnoozeEnd != 0) {
            handler.removeCallbacks(snoozeEnd);
            scheduledSnoozeEnd = 0;
        }

        if (settings.isPausedOrSnoozed() || settings.token().isEmpty()) {
            hiddenRule = null;
            hiddenApp = null;
            if (reported) send(null);
            forget();
            if (settings.token().isEmpty()) status("No token set");
            else if (settings.paused()) status("Paused");
            else status("Snoozed until " + Ui.timeOfDay(snoozeUntil));
            return;
        }
        Media m = current();
        lastMedia = m != null && !m.isShort ? m : null;
        long now = SystemClock.elapsedRealtime();
        // An ad or Short in the middle of a video keeps the video going; on its own it is ignored.
        if (m != null && m.isShort) {
            if (key == null) {
                m = null;
            } else {
                lastPlaying = now;
                lastSeen = now;
                boolean hbDue = failCount > 0 ? now >= nextRetryAt : now - lastSent >= Settings.HEARTBEAT_MS;
                if (reported && hbDue) {
                    // Extrapolate previous video's position so seek right after an ad/Short is still detected.
                    long pos = sentPosition;
                    if (pos >= 0) {
                        pos += (long) ((now - lastSent) * sentSpeed);
                        if (lastDuration > 0) pos = Math.min(pos, lastDuration);
                    }
                    report(now, null, true, pos, pos >= 0 ? lastDuration : 0, sentSpeed > 0 ? sentSpeed : 1f);
                }
                return;
            }
        }
        String k = m == null ? null : m.title + "\n" + m.channel;
        if (m != null && m.playing && !k.equals(key)) {
            if (reported) { send(null); reported = false; }
            key = k;
            title = m.title;
            channel = m.channel;
            startWall = System.currentTimeMillis();
            firstSeen = now;
            lastPlaying = now;
            lastSeen = now;
            lastDuration = m.duration;
            thumbHash = null;
            thumbTried = false;
            failCount = 0;
            nextRetryAt = 0;
        } else if (m != null && k.equals(key)) {
            lastSeen = now;
            lastDuration = m.duration;
            if (m.playing) lastPlaying = now;
        }
        // Stopped: gone from the media controls for a minute (another video only counts once it
        // plays), or paused for longer than the chosen time (0 = no limit).
        boolean same = k != null && k.equals(key);
        long pauseMs = settings.pauseMs();
        if (key != null && (!same
                ? now - lastSeen > Settings.GONE_MS
                : !m.playing && pauseMs > 0 && now - lastPlaying > pauseMs)) {
            if (reported) send(null);
            status("Stopped: " + title);
            forget();
            return;
        }
        if (key == null) {
            if (hiddenRule != null) status("Hidden by rule: \"" + hiddenRule + "\"");
            else status("Running – nothing playing");
            return;
        }
        if (!same) return;
        // Report the video once it has played long enough; after that every minute (paused too),
        // and right away when it is paused, plays again or jumps (seeking).
        boolean due;
        if (!reported) {
            due = m.playing && now - firstSeen >= Settings.MIN_PLAY_MS;
            if (!due && m.playing) status("Seen: " + title + " (counts after 20 s)");
        } else if (failCount > 0) {
            due = now >= nextRetryAt;
        } else if (m.playing != sentPlaying) {
            due = true;
        } else if (now - lastSent >= Settings.HEARTBEAT_MS) {
            due = true;
        } else if (m.position >= 0 && sentPosition >= 0) {
            long expected = sentPosition + (m.playing ? (long) ((now - lastSent) * sentSpeed) : 0);
            due = Math.abs(m.position - expected) > 4_000;
        } else {
            due = false;
        }
        if (due && failCount > 0 && now < nextRetryAt) due = false;
        if (due) report(now, m.metadata, m.playing, m.position, m.duration, m.speed);
    }

    /** Sends the followed video: playing or paused, where in it (position -1 = unknown). The
     *  thumbnail goes along once; afterwards its hash is enough. */
    private void report(long now, MediaMetadata md, boolean playing, long position, long duration, float speed) {
        JSONObject item = new JSONObject();
        try {
            item.put("title", title);
            item.put("channel", channel);
            item.put("start", startWall);
            item.put("paused", !playing);
            if (position >= 0) {
                item.put("position", position);
                item.put("duration", duration);
            }
            if (thumbHash != null) item.put("thumbHash", thumbHash);
            else if (!thumbTried && md != null) {
                thumbTried = true;
                String thumb = thumbnail(md);
                if (thumb != null) item.put("thumb", thumb);
            }
        } catch (JSONException e) {
            return;
        }
        lastSent = now;
        reported = true;
        sentPlaying = playing;
        sentPosition = position;
        sentSpeed = speed;
        send(item);
    }

    /** Hands the followed video to the main screen. During an ad the video's last state stays. */
    private void publish() {
        if (key == null) {
            now = null;
            uiThumb = null;
            uiThumbKey = null;
            return;
        }
        Media m = lastMedia;
        if (m == null || !key.equals(m.title + "\n" + m.channel)) {
            Now old = now;
            if (old != null) old.reported = reported;
            return;
        }
        if (!key.equals(uiThumbKey)) {
            uiThumbKey = key;
            uiThumb = picture(m.metadata, 320);
        }
        Now n = new Now();
        n.app = m.app;
        n.title = m.title;
        n.channel = m.channel;
        n.playing = m.playing;
        n.reported = reported;
        n.firstSeen = firstSeen;
        n.position = m.position;
        n.duration = m.duration;
        n.speed = m.speed;
        n.sampledAt = SystemClock.elapsedRealtime();
        n.thumb = uiThumb;
        now = n;
    }

    private void forget() {
        key = null;
        title = null;
        channel = null;
        thumbHash = null;
        reported = false;
        lastDuration = 0;
        failCount = 0;
        nextRetryAt = 0;
    }

    /** Sends in the background; the answer (thumbnail hash) comes back to the main thread. */
    private void send(JSONObject item) {
        final String url = settings.url();
        final String token = settings.token();
        final String forKey = key;
        final String shown = item == null ? null : (item.optBoolean("paused") ? "Paused: " : "Watching: ") + title;
        network.execute(() -> {
            try {
                Website.SendResult res = Website.send(url, token, item);
                if (res.hasActiveDevice) {
                    updateOtherDevice(res.activeDevice, null, res.activePaused);
                }
                String hash = res.thumb;
                lastOkAt = System.currentTimeMillis();
                lastError = null;
                settings.setLastOk(lastOkAt);
                handler.post(() -> {
                    failCount = 0;
                    nextRetryAt = 0;
                    if (item != null && forKey != null && forKey.equals(key)) {
                        if (hash != null) thumbHash = hash;
                        else if (item.has("thumb")) thumbTried = false;
                    }
                    status(shown != null ? shown : "Running – nothing playing");
                });
            } catch (Exception e) {
                lastError = e.getMessage();
                handler.post(() -> {
                    if (forKey != null && forKey.equals(key)) {
                        failCount++;
                        long delay = BACKOFF_MS[Math.min(failCount - 1, BACKOFF_MS.length - 1)];
                        nextRetryAt = SystemClock.elapsedRealtime() + delay;
                    }
                    if (item != null && item.has("thumb")) thumbTried = false;
                    status("Error: " + e.getMessage());
                });
            }
        });
    }

    /** The video's picture, at most width px wide; null without one. */
    private static Bitmap picture(MediaMetadata md, int width) {
        if (md == null) return null;
        Bitmap b = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        if (b == null || b.getWidth() < 8) return null;
        if (b.getWidth() > width) {
            int h = Math.max(1, Math.round(b.getHeight() * (float) width / b.getWidth()));
            b = Bitmap.createScaledBitmap(b, width, h, true);
        }
        return b;
    }

    /** The video's picture, at most 320 px wide, as base64 JPEG; null without one. */
    private static String thumbnail(MediaMetadata md) {
        Bitmap b = picture(md, 320);
        if (b == null) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, 80, out);
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }

    /** The status line the app shows; only written when it changes (not every 5 seconds). */
    private void status(String text) {
        if (text.equals(lastStatus)) return;
        lastStatus = text;
        String entry = DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date()) + "  " + text;
        settings.setStatus(entry);
        settings.appendStatusLog(entry);
        if (running) foreground(text);
    }

    /**
     * Runs as a foreground service with a quiet status notification, so the phone keeps it alive
     * like a running music player. Without the notification permission Android hides the
     * notification (Android 13+) – the service still counts as foreground.
     */
    private void foreground(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "Status", NotificationManager.IMPORTANCE_MIN);
            channel.setDescription("Shows what Phone Presence reports. Can be turned off; it keeps running.");
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_status)
                .setContentTitle("Phone Presence")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(NOTIFICATION_ID, n);
        } catch (RuntimeException e) {
            // Not allowed right now (started from the background): it runs on as before.
        }
    }
}
