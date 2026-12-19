package de.mikubeam.phonepresence;

import android.content.ComponentName;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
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
 * which video plays: once it has played 20 s, then every minute, and right away when it stops.
 * The same rules as pc-presence on the PC. Android only hands media sessions to an app with
 * notification access, which is why this is a notification listener; it never reads notifications.
 */
public class WatchService extends NotificationListenerService {
    private static final long TICK_MS = 5_000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Network requests run one after another, off the main thread. */
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private MediaSessionManager sessions;
    private ComponentName me;
    private Settings settings;
    private boolean running;

    // The video being followed (main thread only).
    private String key;          // title + channel
    private String title;
    private String channel;
    private long startWall;      // when it started playing (ms since 1970, for the website)
    private long firstSeen;      // elapsedRealtime when first seen playing
    private long lastPlaying;    // elapsedRealtime when last seen playing
    private String thumbHash;    // thumbnail stored on the website
    private boolean thumbTried;
    private boolean reported;    // whether the website shows it
    private long lastSent;
    private String lastStatus;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            try {
                check();
            } catch (RuntimeException e) {
                status("Error: " + e.getMessage());
            }
            handler.postDelayed(this, TICK_MS);
        }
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
        handler.post(tick);
        status("Running – nothing playing");
    }

    @Override
    public void onListenerDisconnected() {
        running = false;
        handler.removeCallbacks(tick);
        if (sessions != null) sessions.removeOnActiveSessionsChangedListener(changed);
        if (reported) send(null);
        forget();
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacks(tick);
        network.shutdown();
        super.onDestroy();
    }

    /** What one media session plays right now. */
    private static final class Media {
        String app, title, channel;
        boolean playing, isShort;
        MediaMetadata metadata;
    }

    /** The playing video of an allowed app, else a paused one, else null. Something shorter than
     *  MIN_LENGTH_MS comes back with isShort (a Short or an ad) when nothing else plays. */
    private Media current() {
        List<MediaController> controllers = sessions.getActiveSessions(me);
        Set<String> apps = settings.apps();
        Media paused = null;
        Media shortOne = null;
        for (MediaController c : controllers) {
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
            long length = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
            if (length > 0 && length < Settings.MIN_LENGTH_MS) {
                if (m.playing && shortOne == null) { m.isShort = true; shortOne = m; }
                continue;
            }
            if (m.playing) return m;
            if (paused == null) paused = m;
        }
        return shortOne != null ? shortOne : paused;
    }

    private static String text(MediaMetadata md, String... keys) {
        for (String k : keys) {
            CharSequence v = md.getText(k);
            if (v != null && v.toString().trim().length() > 0) return v.toString().trim().replaceAll("\\s+", " ");
        }
        return "";
    }

    private void check() {
        if (settings.paused() || settings.token().isEmpty()) {
            if (reported) send(null);
            forget();
            status(settings.token().isEmpty() ? "No token set" : "Paused");
            return;
        }
        Media m = current();
        long now = SystemClock.elapsedRealtime();
        // An ad or Short in the middle of a video keeps the video going; on its own it is ignored.
        if (m != null && m.isShort) {
            if (key == null) {
                m = null;
            } else {
                lastPlaying = now;
                heartbeat(now, null);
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
            thumbHash = null;
            thumbTried = false;
        } else if (m != null && m.playing) {
            lastPlaying = now;
        }
        // Stopped: nothing plays any more, or it has stayed paused for too long.
        boolean same = k != null && k.equals(key);
        if (key != null && !(same && m.playing) && now - lastPlaying > Settings.PAUSE_MS) {
            if (reported) send(null);
            status("Stopped: " + title);
            forget();
            return;
        }
        if (key != null && same && m.playing) heartbeat(now, m.metadata);
        else if (key == null) status("Running – nothing playing");
    }

    /** Reports the followed video once it has played long enough, then every minute. */
    private void heartbeat(long now, MediaMetadata md) {
        if (now - firstSeen < Settings.MIN_PLAY_MS) {
            status("Seen: " + title + " (counts after 20 s)");
            return;
        }
        if (reported && now - lastSent < Settings.HEARTBEAT_MS) return;
        JSONObject item = new JSONObject();
        try {
            item.put("title", title);
            item.put("channel", channel);
            item.put("start", startWall);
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
        send(item);
    }

    private void forget() {
        key = null;
        title = null;
        channel = null;
        thumbHash = null;
        reported = false;
    }

    /** Sends in the background; the answer (thumbnail hash) comes back to the main thread. */
    private void send(JSONObject item) {
        final String url = settings.url();
        final String token = settings.token();
        final String forKey = key;
        final String shown = item == null ? null : title;
        network.execute(() -> {
            try {
                String hash = Website.send(url, token, item);
                handler.post(() -> {
                    if (item != null && forKey != null && forKey.equals(key)) {
                        if (hash != null) thumbHash = hash;
                        else if (item.has("thumb")) thumbTried = false;
                    }
                    status(shown != null ? "Watching: " + shown : "Running – nothing playing");
                });
            } catch (Exception e) {
                handler.post(() -> {
                    // Try again on the next round.
                    if (forKey != null && forKey.equals(key)) lastSent = 0;
                    if (item != null && item.has("thumb")) thumbTried = false;
                    status("Error: " + e.getMessage());
                });
            }
        });
    }

    /** The video's picture, at most 320 px wide, as base64 JPEG; null without one. */
    private static String thumbnail(MediaMetadata md) {
        Bitmap b = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        if (b == null || b.getWidth() < 8) return null;
        if (b.getWidth() > 320) {
            int h = Math.max(1, Math.round(b.getHeight() * 320f / b.getWidth()));
            b = Bitmap.createScaledBitmap(b, 320, h, true);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, 80, out);
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }

    /** The status line the app shows; only written when it changes (not every 5 seconds). */
    private void status(String text) {
        if (text.equals(lastStatus)) return;
        lastStatus = text;
        settings.setStatus(DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date()) + "  " + text);
    }
}
