package de.mikubeam.phonepresence;

import android.Manifest;
import android.app.NotificationManager;
import android.app.StatusBarManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.snackbar.Snackbar;

import java.util.List;
import java.util.Locale;

import de.mikubeam.phonepresence.R.attr;

/**
 * Main screen: what is reported right now (counting on every second), the Sharing switch with
 * Snooze, a collapsible setup checklist, and recent activity.
 */
public class MainActivity extends AppCompatActivity {
    private static final long ACTIVE_POLL_MS = 15_000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Settings settings;
    private boolean resumed;

    private MaterialCardView updateCard;
    private TextView updateText;

    private LinearLayout nowAppBadge, nowErrorBanner, nowOtherDevice, nowBadges;
    private ImageView nowAppIcon, nowPlayOverlay;
    private TextView nowAppName, nowLabel, nowErrorText, nowOtherDeviceText, nowHidden;
    private TextView nowTitle, nowChannel, nowLiveBadge, nowSpeedBadge;
    private TextView nowPosition, nowDuration, nowSent;
    private MaterialButton nowHide;
    private View nowVideo, nowTimes;
    private ShapeableImageView nowThumb;
    private LinearProgressIndicator nowProgress;

    private MaterialSwitch sharing;
    private TextView sharingHint;
    private MaterialButton snoozeButton, resumeButton;

    private View setupHeader;
    private ImageView setupHeaderIcon, setupChevron;
    private TextView setupHeaderTitle, setupHeaderSummary;
    private LinearLayout setupRows;
    private boolean setupExpanded;
    private boolean setupAllRequiredDone;
    private String setupShown = "";

    private View logHeader;
    private TextView logBody;
    private MaterialButton logClear;
    private ImageView logChevron;
    private boolean logExpanded;
    private String logShown = "";

    private TextView footerHint;
    private Object thumbShown;
    private String appIconPkg;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            render();
            handler.postDelayed(this, 1_000);
        }
    };

    private final Runnable pollActive = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            String u = settings.url();
            String t = settings.token();
            if (!t.isEmpty()) {
                new Thread(() -> {
                    try {
                        Website.ActiveInfo info = Website.activeNow(u, t);
                        if (info != null) {
                            WatchService.updateOtherDevice(info.device, info.title, info.paused);
                        } else {
                            WatchService.updateOtherDevice(null, null, null);
                        }
                        runOnUiThread(() -> {
                            if (resumed && !isFinishing() && !isDestroyed()) render();
                        });
                    } catch (Exception e) {
                        // Offline or unreachable: keep last state quietly.
                    }
                }).start();
            }
            handler.postDelayed(this, ACTIVE_POLL_MS);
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
        findViewById(R.id.update_button).setOnClickListener(v ->
                Updates.downloadAndInstall(this, settings.latestApkUrl(), settings.latestVersion()));

        nowAppBadge = findViewById(R.id.now_app_badge);
        nowAppIcon = findViewById(R.id.now_app_icon);
        nowAppName = findViewById(R.id.now_app_name);
        nowLabel = findViewById(R.id.now_label);
        nowHide = findViewById(R.id.now_hide);
        nowErrorBanner = findViewById(R.id.now_error_banner);
        nowErrorText = findViewById(R.id.now_error_text);
        nowOtherDevice = findViewById(R.id.now_other_device);
        nowOtherDeviceText = findViewById(R.id.now_other_device_text);
        nowHidden = findViewById(R.id.now_hidden);
        nowVideo = findViewById(R.id.now_video);
        nowThumb = findViewById(R.id.now_thumb);
        nowPlayOverlay = findViewById(R.id.now_play_overlay);
        nowTitle = findViewById(R.id.now_title);
        nowChannel = findViewById(R.id.now_channel);
        nowBadges = findViewById(R.id.now_badges);
        nowLiveBadge = findViewById(R.id.now_live_badge);
        nowSpeedBadge = findViewById(R.id.now_speed_badge);
        nowProgress = findViewById(R.id.now_progress);
        nowTimes = findViewById(R.id.now_times);
        nowPosition = findViewById(R.id.now_position);
        nowDuration = findViewById(R.id.now_duration);
        nowSent = findViewById(R.id.now_sent);
        nowHide.setOnClickListener(this::showHideMenu);

        sharing = findViewById(R.id.sharing);
        sharingHint = findViewById(R.id.sharing_hint);
        snoozeButton = findViewById(R.id.snooze_button);
        resumeButton = findViewById(R.id.resume_button);

        sharing.setOnCheckedChangeListener((v, on) -> {
            if (on == !settings.isPausedOrSnoozed()) return;
            settings.setSnoozeUntil(0);
            settings.setPaused(!on);
            WatchService.poke();
            SharingTile.refresh(this);
            render();
        });
        snoozeButton.setOnClickListener(this::showSnoozeMenu);
        resumeButton.setOnClickListener(v -> {
            settings.setSnoozeUntil(0);
            settings.setPaused(false);
            WatchService.poke();
            SharingTile.refresh(this);
            render();
        });

        setupHeader = findViewById(R.id.setup_header);
        setupHeaderIcon = findViewById(R.id.setup_header_icon);
        setupHeaderTitle = findViewById(R.id.setup_header_title);
        setupHeaderSummary = findViewById(R.id.setup_header_summary);
        setupChevron = findViewById(R.id.setup_chevron);
        setupRows = findViewById(R.id.setup_rows);
        setupHeader.setOnClickListener(v -> {
            if (!setupAllRequiredDone) return;
            setupExpanded = !setupExpanded;
            setupShown = "";
            renderSetup();
        });

        logHeader = findViewById(R.id.log_header);
        logBody = findViewById(R.id.log_body);
        logClear = findViewById(R.id.log_clear);
        logChevron = findViewById(R.id.log_chevron);
        logHeader.setOnClickListener(v -> {
            logExpanded = !logExpanded;
            logShown = "";
            renderLog();
        });
        logClear.setOnClickListener(v -> {
            settings.clearStatusLog();
            logShown = "";
            renderLog();
        });

        footerHint = findViewById(R.id.footer_hint);

        handleDeepLink(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDeepLink(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (settings.clearExpiredSnooze()) {
            WatchService.poke();
            SharingTile.refresh(this);
        }
        // After an update or a clean-up Android sometimes doesn't reconnect the listener on its own.
        KeepAlive.ensure(this);
        setupShown = "";
        logShown = "";
        handler.post(tick);
        handler.removeCallbacks(pollActive);
        handler.post(pollActive);
        checkForUpdate();
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacks(tick);
        handler.removeCallbacks(pollActive);
        super.onPause();
    }

    // ---------- Deep-link setup (QR code) ----------

    private void handleDeepLink(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return;
        Uri data = intent.getData();
        if (data == null || !"phonepresence".equals(data.getScheme())) return;
        String hostName = data.getHost();
        if ("discord-auth".equals(hostName)) {
            handleDiscordOAuthCallback(data);
            return;
        }
        if (!"setup".equals(hostName)) return;
        String urlParam = data.getQueryParameter("url");
        String tokenParam = data.getQueryParameter("token");
        String dClientId = data.getQueryParameter("discordClientId");
        String dWatchId = data.getQueryParameter("discordWatchingClientId");
        String dBot = data.getQueryParameter("discordBotToken");
        String dUser = data.getQueryParameter("discordUserId");
        boolean hasDiscord = (dClientId != null && !dClientId.trim().isEmpty())
                || (dWatchId != null && !dWatchId.trim().isEmpty())
                || (dBot != null && !dBot.trim().isEmpty())
                || (dUser != null && !dUser.trim().isEmpty());
        // Clear so rotating the screen doesn't re-open the dialog.
        setIntent(new Intent(Intent.ACTION_MAIN));
        if ((tokenParam == null || tokenParam.trim().isEmpty()) && !hasDiscord) {
            Snackbar.make(findViewById(R.id.content), "Setup link is missing a token", Snackbar.LENGTH_LONG).show();
            return;
        }
        String targetUrl = (urlParam == null || urlParam.trim().isEmpty()) ? settings.url() : urlParam.trim();
        Uri parsed = Uri.parse(targetUrl);
        String scheme = parsed.getScheme();
        String host = parsed.getHost();
        if (host == null || host.isEmpty() || (!"https".equals(scheme) && !"http".equals(scheme))) {
            Snackbar.make(findViewById(R.id.content), "Setup link has an invalid website address", Snackbar.LENGTH_LONG).show();
            return;
        }
        String cleanToken = tokenParam == null ? "" : tokenParam.trim();
        StringBuilder msg = new StringBuilder();
        if (!cleanToken.isEmpty()) {
            msg.append("Save website settings?\n\nHost: ").append(host).append("\nToken: ").append(Ui.maskToken(cleanToken));
        } else {
            msg.append("Save Discord fallback settings?");
        }
        if (hasDiscord) {
            msg.append("\n\nAlso import Discord fallback credentials (stored locally on this phone).");
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(hasDiscord && cleanToken.isEmpty() ? "Import Discord setup" : "Import setup")
                .setMessage(msg.toString())
                .setPositiveButton("Save", (d, w) -> {
                    if (!cleanToken.isEmpty()) {
                        settings.setWebsite(targetUrl, cleanToken);
                        WatchService.lastError = null;
                        WatchService.poke();
                    }
                    if (hasDiscord) {
                        settings.setDiscordCredentials(
                                dClientId != null ? dClientId : settings.discordClientId(),
                                dWatchId != null ? dWatchId : settings.discordWatchingClientId(),
                                dBot != null ? dBot : settings.discordBotToken(),
                                dUser != null ? dUser : settings.discordUserId());
                        DiscordFallbackEngine.poke();
                    }
                    setupShown = "";
                    render();
                    Snackbar.make(findViewById(R.id.content), "Settings saved", Snackbar.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void handleDiscordOAuthCallback(Uri data) {
        setIntent(new Intent(Intent.ACTION_MAIN));
        String err = data.getQueryParameter("error");
        if (err != null && !err.isEmpty()) {
            Snackbar.make(findViewById(R.id.content), "Discord login cancelled: " + err, Snackbar.LENGTH_LONG).show();
            return;
        }
        String code = data.getQueryParameter("code");
        String state = data.getQueryParameter("state");
        if (code == null || code.isEmpty() || state == null || state.isEmpty()) {
            Snackbar.make(findViewById(R.id.content), "Invalid Discord login callback", Snackbar.LENGTH_LONG).show();
            return;
        }
        Snackbar.make(findViewById(R.id.content), "Connecting Discord…", Snackbar.LENGTH_SHORT).show();
        new Thread(() -> {
            String error = null;
            try {
                DiscordOAuth.exchangeCode(settings, code, state);
                DiscordFallbackEngine.poke();
            } catch (Exception e) {
                error = e.getMessage() != null ? e.getMessage() : "Discord OAuth failed";
            }
            String finalError = error;
            runOnUiThread(() -> Snackbar.make(
                    findViewById(R.id.content),
                    finalError == null ? "Discord connected for fallback" : "Discord login failed: " + finalError,
                    Snackbar.LENGTH_LONG).show());
        }).start();
    }

    // ---------- Snooze & Quick-Hide ----------

    private void showSnoozeMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, "30 minutes");
        menu.getMenu().add(0, 2, 1, "1 hour");
        menu.getMenu().add(0, 3, 2, "2 hours");
        menu.getMenu().add(0, 4, 3, "Until tomorrow");
        menu.setOnMenuItemClickListener(item -> {
            long now = System.currentTimeMillis();
            long until;
            switch (item.getItemId()) {
                case 1: until = now + 30 * 60_000L; break;
                case 2: until = now + 60 * 60_000L; break;
                case 3: until = now + 2 * 60 * 60_000L; break;
                case 4: until = Ui.nextMidnightMs(); break;
                default: return false;
            }
            settings.setPaused(false);
            settings.setSnoozeUntil(until);
            WatchService.poke();
            SharingTile.refresh(this);
            render();
            return true;
        });
        menu.show();
    }

    private void showHideMenu(View anchor) {
        WatchService.Now n = WatchService.now;
        if (n == null) return;
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, "Hide this title");
        if (n.channel != null && !n.channel.trim().isEmpty()) {
            menu.getMenu().add(0, 2, 1, "Hide this channel");
        }
        menu.setOnMenuItemClickListener(item -> {
            String value = item.getItemId() == 1 ? n.title : n.channel;
            if (value == null || value.trim().isEmpty()) return false;
            boolean added = settings.addHideWord(value);
            WatchService.poke();
            render();
            String msg = added ? "Added to hide list: " + value : "Already in hide list";
            Snackbar.make(findViewById(R.id.content), msg, Snackbar.LENGTH_SHORT).show();
            return true;
        });
        menu.show();
    }

    // ---------- Now ----------

    private void render() {
        if (settings.clearExpiredSnooze()) {
            WatchService.poke();
            SharingTile.refresh(this);
        }
        boolean paused = settings.paused();
        long snoozeUntil = settings.snoozeUntil();
        boolean snoozed = !paused && snoozeUntil > System.currentTimeMillis();
        boolean active = !paused && !snoozed;

        sharing.setChecked(active);
        if (paused) {
            sharingHint.setText("Off: nothing is sent to the website");
            snoozeButton.setVisibility(View.VISIBLE);
            resumeButton.setVisibility(View.GONE);
        } else if (snoozed) {
            sharingHint.setText("Snoozed until " + Ui.timeOfDay(snoozeUntil));
            snoozeButton.setVisibility(View.VISIBLE);
            resumeButton.setVisibility(View.VISIBLE);
        } else {
            sharingHint.setText("On: the website shows your videos");
            snoozeButton.setVisibility(View.VISIBLE);
            resumeButton.setVisibility(View.GONE);
        }

        WatchService.Now n = WatchService.now;
        boolean running = WatchService.connected;
        if (!active || !running || n == null) {
            nowAppBadge.setVisibility(View.GONE);
            nowHide.setVisibility(View.GONE);
            nowVideo.setVisibility(View.GONE);
            nowProgress.setVisibility(View.GONE);
            nowTimes.setVisibility(View.GONE);
            nowBadges.setVisibility(View.GONE);
            thumbShown = null;
            appIconPkg = null;
            if (paused) nowLabel.setText("Sharing is off");
            else if (snoozed) nowLabel.setText("Snoozed until " + Ui.timeOfDay(snoozeUntil));
            else if (!running) nowLabel.setText("Not running");
            else nowLabel.setText("Nothing playing");

            String hRule = WatchService.hiddenRule;
            String hApp = WatchService.hiddenApp;
            if (active && running && hRule != null && !hRule.isEmpty()) {
                String app = hApp != null ? appName(hApp) : "";
                nowHidden.setText(app.isEmpty()
                        ? "Hidden by rule: \"" + hRule + "\""
                        : "Hidden by rule: \"" + hRule + "\" (" + app + ")");
                nowHidden.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_visibility_off, 0, 0, 0);
                nowHidden.getCompoundDrawablesRelative()[0].mutate().setTint(Ui.color(nowHidden, attr.colorOnPrimaryContainer));
                nowHidden.setVisibility(View.VISIBLE);
            } else {
                nowHidden.setVisibility(View.GONE);
            }
        } else {
            nowHidden.setVisibility(View.GONE);
            nowVideo.setVisibility(View.VISIBLE);
            nowHide.setVisibility(View.VISIBLE);
            String app = appName(n.app);
            nowAppBadge.setVisibility(View.VISIBLE);
            nowAppName.setText(app);
            if (!n.app.equals(appIconPkg)) {
                appIconPkg = n.app;
                Drawable icon = appIcon(n.app);
                if (icon != null) {
                    nowAppIcon.setImageDrawable(icon);
                    nowAppIcon.setVisibility(View.VISIBLE);
                } else {
                    nowAppIcon.setVisibility(View.GONE);
                }
            }

            if (!n.reported) {
                long elapsed = SystemClock.elapsedRealtime() - n.firstSeen;
                long remaining = Math.max(0, Math.min(20, (long) Math.ceil((Settings.MIN_PLAY_MS - elapsed) / 1000.0)));
                nowLabel.setText(remaining > 0 ? "Shows in " + remaining + " s" : "Sending soon");
            } else {
                nowLabel.setText(n.playing ? "Watching" : "Paused");
            }

            nowTitle.setText(n.title);
            nowChannel.setText(n.channel);
            nowChannel.setVisibility(n.channel.isEmpty() ? View.GONE : View.VISIBLE);

            boolean isLive = n.playing && n.duration <= 0;
            boolean hasSpeed = Math.abs(n.speed - 1f) > 0.05f;
            nowLiveBadge.setVisibility(isLive ? View.VISIBLE : View.GONE);
            if (hasSpeed) {
                nowSpeedBadge.setText(Ui.formatSpeed(n.speed));
                nowSpeedBadge.setVisibility(View.VISIBLE);
            } else {
                nowSpeedBadge.setVisibility(View.GONE);
            }
            nowBadges.setVisibility(isLive || hasSpeed ? View.VISIBLE : View.GONE);

            nowPlayOverlay.setImageResource(n.playing ? R.drawable.ic_play : R.drawable.ic_pause);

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

        // Other device active banner (only when the winning device on the website isn't "phone").
        String other = WatchService.otherDevice;
        if (other != null && !other.isEmpty()) {
            String otherLabel = "pc".equalsIgnoreCase(other) ? "PC"
                    : other.substring(0, 1).toUpperCase(Locale.ROOT) + other.substring(1);
            boolean otherPaused = WatchService.otherDevicePaused;
            String otherTitle = WatchService.otherDeviceTitle;
            boolean phoneHasVideo = active && running && n != null;
            if (phoneHasVideo) {
                nowOtherDeviceText.setText(otherLabel + " has priority on the website"
                        + (otherPaused ? " (paused)" : " (active)"));
            } else {
                String msg = otherLabel + " is currently shown on the website"
                        + (otherPaused ? " (paused)" : "");
                if (otherTitle != null && !otherTitle.isEmpty()) {
                    msg += "\n" + otherTitle;
                }
                nowOtherDeviceText.setText(msg);
            }
            nowOtherDevice.setVisibility(View.VISIBLE);
        } else {
            nowOtherDevice.setVisibility(View.GONE);
        }

        // Dedicated error banner + normal website status line.
        String error = WatchService.lastError;
        long ok = Math.max(settings.lastOk(), WatchService.lastOkAt);
        String host = Uri.parse(settings.url()).getHost();
        if (paused) {
            nowErrorBanner.setVisibility(View.GONE);
            sent(0, "Turn Sharing on to show your videos again.");
        } else if (snoozed) {
            nowErrorBanner.setVisibility(View.GONE);
            sent(0, "Sharing resumes automatically at " + Ui.timeOfDay(snoozeUntil) + ".");
        } else if (!running) {
            nowErrorBanner.setVisibility(View.VISIBLE);
            nowErrorText.setText("Android hasn't started the app's service. Check the setup below.");
            nowSent.setVisibility(View.GONE);
        } else if (error != null) {
            nowErrorBanner.setVisibility(View.VISIBLE);
            nowErrorText.setText((host != null ? host : "Website") + ": " + error);
            if (ok > 0) {
                sent(R.drawable.ic_cloud_done, "Last successful update " + Ui.ago(ok));
            } else {
                nowSent.setVisibility(View.GONE);
            }
        } else {
            nowErrorBanner.setVisibility(View.GONE);
            if (ok > 0) {
                sent(R.drawable.ic_cloud_done, "Last sent to " + host + " " + Ui.ago(ok));
            } else {
                sent(0, "Start a video in one of your video apps");
            }
        }

        footerHint.setText("A video shows on the website after 20 s of playing and "
                + Ui.pauseHint(settings.pauseMs())
                + ". Anything shorter than 90 s (Shorts, ads) is left out.");

        renderSetup();
        renderLog();
    }

    private void sent(int icon, String text) {
        nowSent.setVisibility(View.VISIBLE);
        nowSent.setText(text);
        nowSent.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
        if (icon != 0) {
            nowSent.getCompoundDrawablesRelative()[0].mutate().setTint(Ui.color(nowSent, attr.colorOnPrimaryContainer));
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

    private Drawable appIcon(String pkg) {
        try {
            return getPackageManager().getApplicationIcon(pkg);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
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
        boolean websiteOk = !token.isEmpty() && error == null;
        boolean allRequired = access && websiteOk && battery;
        setupAllRequiredDone = allRequired;

        int optionalMissing = (!notifications ? 1 : 0) + (Build.VERSION.SDK_INT >= 33 && !tile ? 1 : 0);
        boolean showRows = !allRequired || setupExpanded;

        // Rebuilt only when something changed.
        String state = access + "|" + token.isEmpty() + "|" + error + "|" + battery + "|"
                + notifications + "|" + tile + "|" + showRows + "|" + optionalMissing;
        if (state.equals(setupShown)) return;
        setupShown = state;

        if (allRequired) {
            setupHeaderIcon.setVisibility(View.VISIBLE);
            setupHeaderTitle.setText(setupExpanded ? "Setup" : "All set up");
            if (!setupExpanded && optionalMissing > 0) {
                setupHeaderSummary.setText(optionalMissing + " optional");
                setupHeaderSummary.setVisibility(View.VISIBLE);
            } else {
                setupHeaderSummary.setVisibility(View.GONE);
            }
            setupChevron.setVisibility(View.VISIBLE);
            setupChevron.setRotation(setupExpanded ? 180f : 0f);
        } else {
            setupHeaderIcon.setVisibility(View.GONE);
            setupHeaderTitle.setText("Setup");
            setupHeaderSummary.setVisibility(View.GONE);
            setupChevron.setVisibility(View.GONE);
        }

        setupRows.setVisibility(showRows ? View.VISIBLE : View.GONE);
        if (!showRows) return;

        setupRows.removeAllViews();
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
        View row = LayoutInflater.from(this).inflate(R.layout.row_setup, setupRows, false);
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
        setupRows.addView(row);
    }

    // ---------- Recent activity log ----------

    private void renderLog() {
        List<String> entries = settings.statusLog();
        String state = logExpanded + "|" + String.join("\n", entries);
        if (state.equals(logShown)) return;
        logShown = state;

        logChevron.setRotation(logExpanded ? 180f : 0f);
        logBody.setVisibility(logExpanded ? View.VISIBLE : View.GONE);
        logClear.setVisibility(logExpanded && !entries.isEmpty() ? View.VISIBLE : View.GONE);
        if (!logExpanded) return;

        if (entries.isEmpty()) {
            logBody.setText("No recent activity yet.");
        } else {
            logBody.setText(String.join("\n", entries));
        }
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
                Updates.Release rel = Updates.fetchLatest();
                settings.setLatest(rel.version, rel.apkUrl, System.currentTimeMillis());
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
