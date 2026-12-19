package de.mikubeam.phonepresence;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import de.mikubeam.phonepresence.R.attr;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.MaterialAutoCompleteTextView;
import com.google.android.material.textfield.TextInputEditText;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Settings: which apps count, website and token (with a test), the hide list, version and updates.
 *  Switches save at once, text fields when leaving the screen. */
public class SettingsActivity extends AppCompatActivity {
    private static final String SOURCE = "https://github.com/OctoMiku01/phone-presence";

    private Settings settings;
    private LinearLayout apps;
    private TextInputEditText url, token, hide;
    private TextView testResult, updateResult;
    private MaterialButton test, checkUpdate;
    private boolean updateFound;

    /** An app in the list: package, name, icon. */
    private static final class App {
        String pkg, name;
        android.graphics.drawable.Drawable icon;
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_settings);
        settings = new Settings(this);
        Ui.edgeToEdge(this, findViewById(R.id.root), findViewById(R.id.scroll));
        ((MaterialToolbar) findViewById(R.id.toolbar)).setNavigationOnClickListener(v -> finish());

        apps = findViewById(R.id.apps);
        findViewById(R.id.add_app).setOnClickListener(v -> addApp());
        showApps();

        url = findViewById(R.id.url);
        token = findViewById(R.id.token);
        hide = findViewById(R.id.hide);
        url.setText(settings.url());
        token.setText(settings.token());
        hide.setText(settings.hideText());
        showPauseTime();

        testResult = findViewById(R.id.test_result);
        test = findViewById(R.id.test);
        test.setOnClickListener(v -> testWebsite());

        ((TextView) findViewById(R.id.version)).setText("Version " + Updates.installed(this));
        updateResult = findViewById(R.id.update_result);
        updateResult.setVisibility(View.GONE);
        checkUpdate = findViewById(R.id.check_update);
        checkUpdate.setOnClickListener(v -> {
            if (updateFound) Ui.openLink(this, Updates.RELEASES);
            else checkForUpdate();
        });
        findViewById(R.id.source).setOnClickListener(v -> Ui.openLink(this, SOURCE));
    }

    @Override
    protected void onPause() {
        saveTexts();
        super.onPause();
    }

    private void saveTexts() {
        settings.setWebsite(text(url), text(token));
        settings.setHide(text(hide));
        WatchService.poke();
    }

    private static String text(TextInputEditText field) {
        return field.getText() == null ? "" : field.getText().toString();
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
            settings.setPauseMs(Settings.PAUSE_CHOICES[position]);
            WatchService.poke();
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

    /** Lets you pick any app with a launcher icon (for a video app not known and not seen yet). */
    private void addApp() {
        PackageManager pm = getPackageManager();
        List<ResolveInfo> found = pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        Set<String> shown = new LinkedHashSet<>(Settings.VIDEO_APPS);
        shown.addAll(settings.seen());
        shown.addAll(settings.apps());
        List<App> list = new ArrayList<>();
        Set<String> added = new LinkedHashSet<>();
        for (ResolveInfo r : found) {
            String pkg = r.activityInfo.packageName;
            if (pkg.equals(getPackageName()) || shown.contains(pkg) || !added.add(pkg)) continue;
            App app = new App();
            app.pkg = pkg;
            app.name = r.loadLabel(pm).toString();
            list.add(app);
        }
        Collections.sort(list, (a, b) -> a.name.compareToIgnoreCase(b.name));
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) names[i] = list.get(i).name;
        new MaterialAlertDialogBuilder(this)
                .setTitle("Add app")
                .setItems(names, (d, i) -> {
                    String pkg = list.get(i).pkg;
                    settings.addSeen(pkg);   // stays in the list even when switched off later
                    settings.setApp(pkg, true);
                    WatchService.poke();
                    showApps();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---------- Website ----------

    private void testWebsite() {
        saveTexts();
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
        if (icon != 0) view.getCompoundDrawablesRelative()[0].setTint(color);
    }

    // ---------- Updates ----------

    private void checkForUpdate() {
        checkUpdate.setEnabled(false);
        result(updateResult, 0, "Looking on GitHub…");
        new Thread(() -> {
            String latest = null, error = null;
            try {
                latest = Updates.latest();
                settings.setLatest(latest, System.currentTimeMillis());
            } catch (Exception e) {
                error = "GitHub not reachable";
            }
            String l = latest, err = error;
            runOnUiThread(() -> {
                checkUpdate.setEnabled(true);
                if (err != null) {
                    result(updateResult, R.drawable.ic_error, err);
                } else if (Updates.newer(l, Updates.installed(this))) {
                    updateFound = true;
                    checkUpdate.setText("Download");
                    result(updateResult, R.drawable.ic_download, "Version " + l + " is available");
                } else {
                    result(updateResult, R.drawable.ic_check_circle, "You have the newest version");
                }
            });
        }).start();
    }
}
