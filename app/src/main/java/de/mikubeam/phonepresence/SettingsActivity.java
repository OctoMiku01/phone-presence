package de.mikubeam.phonepresence;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.MaterialAutoCompleteTextView;
import com.google.android.material.textfield.TextInputEditText;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import de.mikubeam.phonepresence.R.attr;

/** Settings: which apps count, website and token (with a test), hide chips, version and updates. */
public class SettingsActivity extends AppCompatActivity {
    private static final String SOURCE = "https://github.com/OctoMiku01/phone-presence";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Settings settings;
    private LinearLayout apps;
    private TextInputEditText url, token, hideInput;
    private TextInputEditText discordClientId, discordWatchId, discordBotToken, discordUserId;
    private ChipGroup hideChips;
    private TextView testResult, updateResult, savedIndicator, discordStatus, discordTestResult;
    private MaterialButton test, checkUpdate, discordOAuthBtn, discordTestBtn;
    private boolean updateFound;
    private String latestVersion = "";
    private String latestApkUrl = "";
    private String lastSavedUrl = "";
    private String lastSavedToken = "";
    private String lastSavedDiscord = "";

    private final Runnable hideSaved = () -> {
        if (savedIndicator == null) return;
        savedIndicator.animate().alpha(0f).setDuration(250).withEndAction(() ->
                savedIndicator.setVisibility(View.GONE)).start();
    };

    private final Runnable saveWebsiteDebounced = () -> saveWebsite(true);
    private final Runnable saveDiscordDebounced = () -> saveDiscordCreds(true);

    /** An app in the list: package, name, icon. */
    private static final class App {
        String pkg, name;
        Drawable icon;
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_settings);
        settings = new Settings(this);
        Ui.edgeToEdge(this, findViewById(R.id.root), findViewById(R.id.scroll));
        ((MaterialToolbar) findViewById(R.id.toolbar)).setNavigationOnClickListener(v -> finish());

        savedIndicator = findViewById(R.id.saved_indicator);

        apps = findViewById(R.id.apps);
        findViewById(R.id.add_app).setOnClickListener(v -> addApp());
        showApps();

        url = findViewById(R.id.url);
        token = findViewById(R.id.token);
        lastSavedUrl = settings.url();
        lastSavedToken = settings.token();
        url.setText(lastSavedUrl);
        token.setText(lastSavedToken);

        TextWatcher websiteWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                handler.removeCallbacks(saveWebsiteDebounced);
                handler.postDelayed(saveWebsiteDebounced, 700);
            }
        };
        url.addTextChangedListener(websiteWatcher);
        token.addTextChangedListener(websiteWatcher);

        showPauseTime();

        hideChips = findViewById(R.id.hide_chips);
        hideInput = findViewById(R.id.hide_input);
        findViewById(R.id.hide_add).setOnClickListener(v -> addHideEntry());
        hideInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                addHideEntry();
                return true;
            }
            return false;
        });
        showHideChips();

        testResult = findViewById(R.id.test_result);
        test = findViewById(R.id.test);
        test.setOnClickListener(v -> testWebsite());

        initDiscordSettings();

        ((TextView) findViewById(R.id.version)).setText("Version " + Updates.installed(this));
        updateResult = findViewById(R.id.update_result);
        updateResult.setVisibility(View.GONE);
        checkUpdate = findViewById(R.id.check_update);
        latestVersion = settings.latestVersion();
        latestApkUrl = settings.latestApkUrl();
        if (!latestVersion.isEmpty() && Updates.newer(latestVersion, Updates.installed(this))) {
            updateFound = true;
            checkUpdate.setText("Download");
            result(updateResult, R.drawable.ic_download, "Version " + latestVersion + " is available");
        }
        checkUpdate.setOnClickListener(v -> {
            if (updateFound) Updates.downloadAndInstall(this, latestApkUrl, latestVersion);
            else checkForUpdate();
        });
        findViewById(R.id.source).setOnClickListener(v -> Ui.openLink(this, SOURCE));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshDiscordStatus();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(saveWebsiteDebounced);
        handler.removeCallbacks(saveDiscordDebounced);
        saveWebsite(false);
        saveDiscordCreds(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(hideSaved);
        handler.removeCallbacks(saveWebsiteDebounced);
        handler.removeCallbacks(saveDiscordDebounced);
        super.onDestroy();
    }

    private void saveWebsite(boolean feedback) {
        String u = text(url).trim();
        String t = text(token).trim();
        String normalizedUrl = u.isEmpty() ? Settings.DEFAULT_URL : u;
        while (normalizedUrl.endsWith("/")) normalizedUrl = normalizedUrl.substring(0, normalizedUrl.length() - 1);
        if (normalizedUrl.isEmpty()) normalizedUrl = Settings.DEFAULT_URL;
        if (normalizedUrl.equals(lastSavedUrl) && t.equals(lastSavedToken)) return;
        lastSavedUrl = normalizedUrl;
        lastSavedToken = t;
        settings.setWebsite(normalizedUrl, t);
        WatchService.poke();
        if (feedback) showSaved();
    }

    private void showSaved() {
        handler.removeCallbacks(hideSaved);
        savedIndicator.animate().cancel();
        savedIndicator.setVisibility(View.VISIBLE);
        savedIndicator.setAlpha(1f);
        handler.postDelayed(hideSaved, 2_000);
    }

    private static String text(TextInputEditText field) {
        return field.getText() == null ? "" : field.getText().toString();
    }

    // ---------- Hide list chips ----------

    private void showHideChips() {
        hideChips.removeAllViews();
        List<String> words = settings.hideWords();
        hideChips.setVisibility(words.isEmpty() ? View.GONE : View.VISIBLE);
        for (String w : words) {
            Chip chip = new Chip(this);
            chip.setText(w);
            chip.setCloseIconVisible(true);
            chip.setCheckable(false);
            chip.setOnCloseIconClickListener(v -> {
                if (settings.removeHideWord(w)) {
                    WatchService.poke();
                    showHideChips();
                    showSaved();
                }
            });
            hideChips.addView(chip);
        }
    }

    private void addHideEntry() {
        String raw = text(hideInput).trim();
        if (raw.isEmpty()) return;
        boolean added = settings.addHideWord(raw);
        hideInput.setText("");
        if (added) {
            WatchService.poke();
            showHideChips();
            showSaved();
        }
    }

    // ---------- Paused videos ----------

    private void showPauseTime() {
        MaterialAutoCompleteTextView box = findViewById(R.id.pause_time);
        box.setSimpleItems(Settings.PAUSE_NAMES);
        long current = settings.pauseMs();
        int index = 2;
        for (int i = 0; i < Settings.PAUSE_CHOICES.length; i++) if (Settings.PAUSE_CHOICES[i] == current) index = i;
        box.setText(Settings.PAUSE_NAMES[index], false);
        box.setOnItemClickListener((parent, view, position, id) -> {
            if (settings.pauseMs() == Settings.PAUSE_CHOICES[position]) return;
            settings.setPauseMs(Settings.PAUSE_CHOICES[position]);
            WatchService.poke();
            showSaved();
        });
    }

    // ---------- Apps ----------

    /** Installed known video apps, apps seen playing something and the chosen ones; on first, then by name. */
    private void showApps() {
        Set<String> chosen = settings.apps();
        Set<String> pkgs = new LinkedHashSet<>(Settings.VIDEO_APPS);
        pkgs.addAll(settings.seen());
        pkgs.addAll(chosen);
        pkgs.remove(getPackageName());
        List<App> list = new ArrayList<>();
        for (String pkg : pkgs) {
            App app = load(pkg);
            if (app != null) list.add(app);
        }
        Collections.sort(list, (a, b) -> {
            boolean x = chosen.contains(a.pkg), y = chosen.contains(b.pkg);
            if (x != y) return x ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        apps.removeAllViews();
        for (App app : list) {
            View row = LayoutInflater.from(this).inflate(R.layout.row_app, apps, false);
            ((ImageView) row.findViewById(R.id.icon)).setImageDrawable(app.icon);
            ((TextView) row.findViewById(R.id.name)).setText(app.name);
            ((TextView) row.findViewById(R.id.detail)).setText(app.pkg);
            MaterialSwitch toggle = row.findViewById(R.id.toggle);
            toggle.setChecked(chosen.contains(app.pkg));
            toggle.setOnCheckedChangeListener((v, on) -> {
                settings.setApp(app.pkg, on);
                WatchService.poke();
                showSaved();
            });
            row.setOnClickListener(v -> toggle.toggle());
            apps.addView(row);
        }
    }

    /** The app if installed, else null. */
    private App load(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
            App app = new App();
            app.pkg = pkg;
            app.name = pm.getApplicationLabel(info).toString();
            app.icon = pm.getApplicationIcon(info);
            return app;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    /** Custom searchable app picker with real icons, display names, and package names. */
    private void addApp() {
        PackageManager pm = getPackageManager();
        List<ResolveInfo> found = pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        Set<String> shown = new LinkedHashSet<>(Settings.VIDEO_APPS);
        shown.addAll(settings.seen());
        shown.addAll(settings.apps());
        List<App> all = new ArrayList<>();
        Set<String> added = new LinkedHashSet<>();
        for (ResolveInfo r : found) {
            String pkg = r.activityInfo.packageName;
            if (pkg.equals(getPackageName()) || shown.contains(pkg) || !added.add(pkg)) continue;
            App app = new App();
            app.pkg = pkg;
            app.name = r.loadLabel(pm).toString();
            app.icon = r.loadIcon(pm);
            all.add(app);
        }
        Collections.sort(all, (a, b) -> a.name.compareToIgnoreCase(b.name));

        View view = LayoutInflater.from(this).inflate(R.layout.dialog_add_app, null);
        TextInputEditText search = view.findViewById(R.id.app_search);
        ListView listView = view.findViewById(R.id.app_list);
        TextView empty = view.findViewById(R.id.app_empty);

        List<App> filtered = new ArrayList<>(all);
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return filtered.size(); }
            @Override public App getItem(int position) { return filtered.get(position); }
            @Override public long getItemId(int position) { return position; }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View row = convertView != null ? convertView
                        : LayoutInflater.from(SettingsActivity.this).inflate(R.layout.row_add_app, parent, false);
                App app = filtered.get(position);
                ((ImageView) row.findViewById(R.id.icon)).setImageDrawable(app.icon);
                ((TextView) row.findViewById(R.id.name)).setText(app.name);
                ((TextView) row.findViewById(R.id.pkg)).setText(app.pkg);
                return row;
            }
        };
        listView.setAdapter(adapter);
        empty.setVisibility(filtered.isEmpty() ? View.VISIBLE : View.GONE);
        listView.setVisibility(filtered.isEmpty() ? View.GONE : View.VISIBLE);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Add app")
                .setView(view)
                .setNegativeButton("Cancel", null)
                .show();

        listView.setOnItemClickListener((parent, v, pos, id) -> {
            if (pos < 0 || pos >= filtered.size()) return;
            String pkg = filtered.get(pos).pkg;
            settings.addSeen(pkg);   // stays in the list even when switched off later
            settings.setApp(pkg, true);
            WatchService.poke();
            showApps();
            showSaved();
            dialog.dismiss();
        });

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                filtered.clear();
                for (App app : all) {
                    if (q.isEmpty()
                            || app.name.toLowerCase(Locale.ROOT).contains(q)
                            || app.pkg.toLowerCase(Locale.ROOT).contains(q)) {
                        filtered.add(app);
                    }
                }
                adapter.notifyDataSetChanged();
                boolean none = filtered.isEmpty();
                empty.setVisibility(none ? View.VISIBLE : View.GONE);
                listView.setVisibility(none ? View.GONE : View.VISIBLE);
            }
        });
    }

    // ---------- Website ----------

    private void testWebsite() {
        handler.removeCallbacks(saveWebsiteDebounced);
        saveWebsite(true);
        String u = settings.url(), t = settings.token();
        test.setEnabled(false);
        result(testResult, 0, "Testing…");
        new Thread(() -> {
            String error = null;
            if (t.isEmpty()) error = "Enter the token first";
            else {
                try {
                    Website.test(u, t);
                } catch (Exception e) {
                    error = e.getMessage() != null && !e.getMessage().isEmpty() ? e.getMessage() : "Website not reachable";
                }
            }
            String finalError = error;
            runOnUiThread(() -> {
                test.setEnabled(true);
                if (finalError == null) {
                    WatchService.lastError = null;
                    WatchService.poke();
                    result(testResult, R.drawable.ic_check_circle, "Website and token work");
                } else {
                    result(testResult, R.drawable.ic_error, finalError);
                }
            });
        }).start();
    }

    private void result(TextView view, int icon, String text) {
        view.setVisibility(View.VISIBLE);
        view.setText(text);
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
        int color = Ui.color(view, icon == R.drawable.ic_error ? attr.colorError
                : icon == 0 ? attr.colorOnSurfaceVariant : attr.colorPrimary);
        view.setTextColor(color);
        if (icon != 0) view.getCompoundDrawablesRelative()[0].mutate().setTint(color);
    }

    // ---------- Discord Fallback ----------

    private void initDiscordSettings() {
        discordStatus = findViewById(R.id.discord_status);
        discordTestResult = findViewById(R.id.discord_test_result);
        discordClientId = findViewById(R.id.discord_client_id);
        discordWatchId = findViewById(R.id.discord_watch_id);
        discordBotToken = findViewById(R.id.discord_bot_token);
        discordUserId = findViewById(R.id.discord_user_id);
        discordOAuthBtn = findViewById(R.id.discord_oauth_btn);
        discordTestBtn = findViewById(R.id.discord_test_btn);

        MaterialAutoCompleteTextView modeBox = findViewById(R.id.discord_mode);
        modeBox.setSimpleItems(Settings.DISCORD_MODE_NAMES);
        String curMode = settings.discordMode();
        int modeIdx = 0;
        for (int i = 0; i < Settings.DISCORD_MODES.length; i++) {
            if (Settings.DISCORD_MODES[i].equals(curMode)) modeIdx = i;
        }
        modeBox.setText(Settings.DISCORD_MODE_NAMES[modeIdx], false);
        modeBox.setOnItemClickListener((parent, view, pos, id) -> {
            settings.setDiscordMode(Settings.DISCORD_MODES[pos]);
            DiscordFallbackEngine.poke();
            showSaved();
            refreshDiscordStatus();
        });

        MaterialSwitch mSw = findViewById(R.id.discord_music_switch);
        MaterialSwitch wSw = findViewById(R.id.discord_watching_switch);
        MaterialSwitch gSw = findViewById(R.id.discord_games_switch);
        MaterialSwitch sSw = findViewById(R.id.discord_spotify_switch);
        mSw.setChecked(settings.discordMusicEnabled());
        wSw.setChecked(settings.discordWatchingEnabled());
        gSw.setChecked(settings.discordGamesEnabled());
        sSw.setChecked(settings.discordSpotifyStepAside());
        mSw.setOnCheckedChangeListener((v, on) -> { settings.setDiscordMusicEnabled(on); DiscordFallbackEngine.poke(); showSaved(); });
        wSw.setOnCheckedChangeListener((v, on) -> { settings.setDiscordWatchingEnabled(on); DiscordFallbackEngine.poke(); showSaved(); });
        gSw.setOnCheckedChangeListener((v, on) -> { settings.setDiscordGamesEnabled(on); DiscordFallbackEngine.poke(); showSaved(); });
        sSw.setOnCheckedChangeListener((v, on) -> { settings.setDiscordSpotifyStepAside(on); DiscordFallbackEngine.poke(); showSaved(); });

        String cId = settings.discordClientId();
        String wId = settings.discordWatchingClientId();
        String bot = settings.discordBotToken();
        String uid = settings.discordUserId();
        discordClientId.setText(cId);
        discordWatchId.setText(wId);
        discordBotToken.setText(bot);
        discordUserId.setText(uid);
        lastSavedDiscord = cId + "\n" + wId + "\n" + bot + "\n" + uid;

        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                handler.removeCallbacks(saveDiscordDebounced);
                handler.postDelayed(saveDiscordDebounced, 700);
            }
        };
        discordClientId.addTextChangedListener(watcher);
        discordWatchId.addTextChangedListener(watcher);
        discordBotToken.addTextChangedListener(watcher);
        discordUserId.addTextChangedListener(watcher);

        discordOAuthBtn.setOnClickListener(v -> {
            handler.removeCallbacks(saveDiscordDebounced);
            saveDiscordCreds(false);
            if (settings.discordOAuthConnected()) {
                settings.clearDiscordOAuthTokens();
                DiscordFallbackEngine.poke();
                refreshDiscordStatus();
                result(discordTestResult, R.drawable.ic_check_circle, "Disconnected Discord OAuth2");
                return;
            }
            String appId = settings.discordClientId();
            if (appId.isEmpty()) appId = settings.discordWatchingClientId();
            if (appId.isEmpty()) {
                result(discordTestResult, R.drawable.ic_error, "Enter Music (or Watching) Client ID first");
                return;
            }
            try {
                String authUrl = DiscordOAuth.startAuth(settings, appId);
                Ui.openLink(this, authUrl);
            } catch (Exception e) {
                result(discordTestResult, R.drawable.ic_error, "Could not start Discord login: " + e.getMessage());
            }
        });

        discordTestBtn.setOnClickListener(v -> {
            handler.removeCallbacks(saveDiscordDebounced);
            saveDiscordCreds(true);
            String c = settings.discordClientId();
            String w = settings.discordWatchingClientId();
            String b = settings.discordBotToken();
            discordTestBtn.setEnabled(false);
            result(discordTestResult, 0, "Testing Discord…");
            new Thread(() -> {
                String msg;
                boolean ok;
                try {
                    msg = DiscordSite.testDiscord(c, w, b);
                    ok = true;
                } catch (Exception e) {
                    msg = e.getMessage() != null ? e.getMessage() : "Discord check failed";
                    ok = false;
                }
                String fMsg = msg;
                boolean fOk = ok;
                runOnUiThread(() -> {
                    discordTestBtn.setEnabled(true);
                    result(discordTestResult, fOk ? R.drawable.ic_check_circle : R.drawable.ic_error, fMsg);
                });
            }).start();
        });

        refreshDiscordStatus();
    }

    private void saveDiscordCreds(boolean feedback) {
        String c = text(discordClientId).trim();
        String w = text(discordWatchId).trim();
        String b = text(discordBotToken).trim();
        String u = text(discordUserId).trim();
        String sig = c + "\n" + w + "\n" + b + "\n" + u;
        if (sig.equals(lastSavedDiscord)) return;
        lastSavedDiscord = sig;
        settings.setDiscordCredentials(c, w, b, u);
        DiscordFallbackEngine.poke();
        if (feedback) showSaved();
        refreshDiscordStatus();
    }

    private void refreshDiscordStatus() {
        if (discordStatus == null || discordOAuthBtn == null) return;
        String oauth = settings.discordOAuthConnected() ? "OAuth2 connected" : "OAuth2 not connected";
        String summary = DiscordFallbackEngine.statusSummary;
        String err = DiscordFallbackEngine.lastError;
        String line = "Status: " + summary + " · " + oauth;
        if (err != null && !err.isEmpty() && !summary.contains(err)) {
            line += " (" + err + ")";
        }
        discordStatus.setText(line);
        discordOAuthBtn.setText(settings.discordOAuthConnected() ? "Disconnect Discord" : "Connect Discord");
    }

    // ---------- Updates ----------

    private void checkForUpdate() {
        checkUpdate.setEnabled(false);
        result(updateResult, 0, "Looking on GitHub…");
        new Thread(() -> {
            Updates.Release rel = null;
            String error = null;
            try {
                rel = Updates.fetchLatest();
                settings.setLatest(rel.version, rel.apkUrl, System.currentTimeMillis());
            } catch (Exception e) {
                error = "GitHub not reachable";
            }
            Updates.Release found = rel;
            String err = error;
            runOnUiThread(() -> {
                checkUpdate.setEnabled(true);
                if (err != null) {
                    result(updateResult, R.drawable.ic_error, err);
                } else if (found != null && Updates.newer(found.version, Updates.installed(this))) {
                    updateFound = true;
                    latestVersion = found.version;
                    latestApkUrl = found.apkUrl;
                    checkUpdate.setText("Download");
                    result(updateResult, R.drawable.ic_download, "Version " + found.version + " is available");
                } else {
                    result(updateResult, R.drawable.ic_check_circle, "You have the newest version");
                }
            });
        }).start();
    }
}
