package de.mikubeam.phonepresence;

import android.Manifest;
import android.app.NotificationManager;
import android.app.StatusBarManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import de.mikubeam.phonepresence.R.attr;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;

/**
 * Main screen: what is reported right now (counting on every second), the Sharing switch and a
 * setup checklist (notification access, website, battery, status notification, Quick Settings tile).
 */
public class MainActivity extends AppCompatActivity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Settings settings;

    private MaterialCardView updateCard;
    private TextView updateText;
    private TextView nowLabel, nowTitle, nowChannel, nowPosition, nowDuration, nowSent;
    private View nowVideo, nowTimes;
    private ShapeableImageView nowThumb;
    private LinearProgressIndicator nowProgress;
    private MaterialSwitch sharing;
    private TextView sharingHint;
    private LinearLayout setup;
    private String setupShown = "";
    private Object thumbShown;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            render();
            handler.postDelayed(this, 1_000);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_main);
        settings = new Settings(this);
        Ui.edgeToEdge(this, findViewById(R.id.root), findViewById(R.id.scroll));

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        MenuItem item = toolbar.getMenu().add("Settings").setIcon(R.drawable.ic_settings);
        item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        item.setOnMenuItemClickListener(i -> {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        });

        updateCard = findViewById(R.id.update_card);
        updateText = findViewById(R.id.update_text);
        findViewById(R.id.update_button).setOnClickListener(v -> Ui.openLink(this, Updates.RELEASES));

        nowLabel = findViewById(R.id.now_label);
        nowVideo = findViewById(R.id.now_video);
        nowThumb = findViewById(R.id.now_thumb);
        nowTitle = findViewById(R.id.now_title);
        nowChannel = findViewById(R.id.now_channel);
        nowProgress = findViewById(R.id.now_progress);
        nowTimes = findViewById(R.id.now_times);
        nowPosition = findViewById(R.id.now_position);
        nowDuration = findViewById(R.id.now_duration);
        nowSent = findViewById(R.id.now_sent);

        sharing = findViewById(R.id.sharing);
        sharingHint = findViewById(R.id.sharing_hint);
        sharing.setOnCheckedChangeListener((v, on) -> {
            if (on == !settings.paused()) return;
            settings.setPaused(!on);
            WatchService.poke();
            SharingTile.refresh(this);
            render();
        });
        setup = findViewById(R.id.setup);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // After an update or a clean-up Android sometimes doesn't reconnect the listener on its own.
        KeepAlive.ensure(this);
        setupShown = "";
        handler.post(tick);
        checkForUpdate();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(tick);
        super.onPause();
    }

    // ---------- Now ----------

    private void render() {
        boolean paused = settings.paused();
        sharing.setChecked(!paused);
        sharingHint.setText(paused ? "Off: nothing is sent to the website" : "On: the website shows your videos");

        WatchService.Now n = WatchService.now;
        boolean running = WatchService.connected;
        if (paused || !running || n == null) {
            nowVideo.setVisibility(View.GONE);
            nowProgress.setVisibility(View.GONE);
            nowTimes.setVisibility(View.GONE);
            thumbShown = null;
            nowLabel.setText(paused ? "Sharing is off" : !running ? "Not running" : "Nothing playing");
        } else {
            nowVideo.setVisibility(View.VISIBLE);
            String app = appName(n.app);
            nowLabel.setText(!n.reported ? "Seen in " + app + " · shows after 20 s"
                    : (n.playing ? "Watching" : "Paused") + " · " + app);
            nowTitle.setText(n.title);
            nowChannel.setText(n.channel);
            nowChannel.setVisibility(n.channel.isEmpty() ? View.GONE : View.VISIBLE);
            if (thumbShown != (n.thumb != null ? n.thumb : n.title)) {
                thumbShown = n.thumb != null ? n.thumb : n.title;
                if (n.thumb != null) {
                    nowThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    nowThumb.setImageBitmap(n.thumb);
                } else {
                    nowThumb.setScaleType(ImageView.ScaleType.CENTER);
                    nowThumb.setImageResource(R.drawable.ic_play);
                }
            }
            long pos = n.positionNow();
            boolean known = pos >= 0 && n.duration > 0;
            nowProgress.setVisibility(known ? View.VISIBLE : View.GONE);
            nowTimes.setVisibility(known ? View.VISIBLE : View.GONE);
            if (known) {
                nowProgress.setProgressCompat((int) (pos * 1000 / n.duration), false);
                nowPosition.setText(Ui.clock(pos));
                nowDuration.setText(Ui.clock(n.duration));
            }
        }

        // The website's last answer.
        String error = WatchService.lastError;
        long ok = Math.max(settings.lastOk(), WatchService.lastOkAt);
        String host = Uri.parse(settings.url()).getHost();
        if (paused) {
            sent(0, "Turn Sharing on to show your videos again.");
        } else if (!running) {
            sent(R.drawable.ic_error, "Android hasn't started the app's service. Check the setup below.");
        } else if (error != null) {
            sent(R.drawable.ic_error, host + ": " + error);
        } else if (ok > 0) {
            sent(R.drawable.ic_cloud_done, "Last sent to " + host + " " + Ui.ago(ok));
        } else {
            sent(0, "Start a video in one of your video apps");
        }
        renderSetup();
    }

    private void sent(int icon, String text) {
        nowSent.setText(text);
        nowSent.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
        if (icon != 0) {
            nowSent.getCompoundDrawablesRelative()[0].setTint(Ui.color(nowSent, attr.colorOnPrimaryContainer));
        }
    }

    private String appName(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    // ---------- Setup checklist ----------

    private void renderSetup() {
        boolean access = KeepAlive.hasAccess(this);
        String token = settings.token();
        String error = WatchService.lastError;
        boolean battery = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        boolean notifications = getSystemService(NotificationManager.class).areNotificationsEnabled();
        boolean tile = settings.tileAdded();
        // Rebuilt only when something changed.
        String state = access + "|" + token.isEmpty() + "|" + error + "|" + battery + "|" + notifications + "|" + tile;
        if (state.equals(setupShown)) return;
        setupShown = state;
        while (setup.getChildCount() > 1) setup.removeViewAt(1);

        row(access, true, "Notification access",
                access ? "Lets the app see what video apps play" : "Needed: Android only shows other apps' playback to apps with it",
                "Allow", () -> Ui.open(this, new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        if (token.isEmpty()) {
            row(false, true, "Website", "Enter your website's token", "Set up",
                    () -> startActivity(new Intent(this, SettingsActivity.class)));
        } else if (error != null) {
            row(false, true, "Website", error, "Check",
                    () -> startActivity(new Intent(this, SettingsActivity.class)));
        } else {
            row(true, true, "Website", Uri.parse(settings.url()).getHost(), null, null);
        }
        row(battery, true, "Battery unrestricted",
                battery ? "The phone doesn't pause the app" : "Otherwise the phone may stop the app in the background",
                "Change", () -> Ui.open(this, new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", getPackageName(), null))));
        row(notifications, false, "Status notification",
                notifications ? "Shows what is sent, quietly" : "Optional: a quiet notification with what is sent",
                "Allow", this::askNotifications);
        if (Build.VERSION.SDK_INT >= 33) {
            row(tile, false, "Sharing tile",
                    tile ? "In your Quick Settings" : "Optional: turn Sharing off from Quick Settings",
                    "Add", this::addTile);
        }
    }

    /** One checklist row. required: a missing step is shown as a problem, else as optional. */
    private void row(boolean done, boolean required, String text, String detail, String action, Runnable onAction) {
        View row = LayoutInflater.from(this).inflate(R.layout.row_setup, setup, false);
        ImageView icon = row.findViewById(R.id.icon);
        icon.setImageResource(done ? R.drawable.ic_check_circle : R.drawable.ic_error);
        icon.setColorFilter(Ui.color(row, done ? attr.colorPrimary : required ? attr.colorError : attr.colorOnSurfaceVariant));
        ((TextView) row.findViewById(R.id.text)).setText(text);
        TextView d = row.findViewById(R.id.detail);
        d.setText(detail);
        Button button = row.findViewById(R.id.action);
        if (done || action == null) {
            button.setVisibility(View.GONE);
        } else {
            button.setText(action);
            button.setOnClickListener(v -> onAction.run());
        }
        setup.addView(row);
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !settings.askedNotifications()) {
            settings.setAskedNotifications();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        } else {
            Ui.open(this, new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName()));
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        setupShown = "";
        // The status notification is created when the service connects: show it right away.
        WatchService.poke();
    }

    private void addTile() {
        if (Build.VERSION.SDK_INT < 33) return;
        getSystemService(StatusBarManager.class).requestAddTileService(
                new ComponentName(this, SharingTile.class), "Sharing",
                Icon.createWithResource(this, R.drawable.ic_status), getMainExecutor(),
                result -> {
                    if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED
                            || result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                        settings.setTileAdded(true);
                        setupShown = "";
                    }
                });
    }

    // ---------- Update ----------

    private void checkForUpdate() {
        showUpdate();
        if (System.currentTimeMillis() - settings.latestCheckedAt() < Updates.CHECK_EVERY_MS) return;
        new Thread(() -> {
            try {
                String latest = Updates.latest();
                settings.setLatest(latest, System.currentTimeMillis());
                runOnUiThread(this::showUpdate);
            } catch (Exception e) {
                // No network or GitHub not reachable: next time.
            }
        }).start();
    }

    private void showUpdate() {
        String latest = settings.latestVersion();
        boolean newer = !latest.isEmpty() && Updates.newer(latest, Updates.installed(this));
        updateCard.setVisibility(newer ? View.VISIBLE : View.GONE);
        if (newer) updateText.setText("Version " + latest + " is available (you have " + Updates.installed(this) + ")");
    }
}
