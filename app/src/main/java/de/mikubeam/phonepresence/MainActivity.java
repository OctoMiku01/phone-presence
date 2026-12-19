package de.mikubeam.phonepresence;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings.Secure;
import android.service.notification.NotificationListenerService;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** The app's only screen: notification access, website + token, the video apps, pause, status. */
public class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Settings settings;
    private TextView access;
    private TextView status;
    private Button grant;

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            showState();
            handler.postDelayed(this, 2_000);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        settings = new Settings(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);

        TextView heading = new TextView(this);
        heading.setText("Phone Presence");
        heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(heading);
        root.addView(note("Shows the video you're watching on your website (\"Watching\" in the \"Right now\" box). "
                + "Songs stay with your scrobbler app."));

        access = new TextView(this);
        access.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        access.setPadding(0, dp(16), 0, dp(4));
        root.addView(access);
        grant = new Button(this);
        grant.setText("Open notification access");
        grant.setOnClickListener(v -> startActivity(new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        root.addView(grant);
        root.addView(note("Android only lets apps with notification access see what other apps play. "
                + "Phone Presence reads no notifications."));

        status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        status.setPadding(0, dp(16), 0, dp(8));
        root.addView(status);

        root.addView(label("Website"));
        EditText url = field(settings.url(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        root.addView(url);

        root.addView(label("Token (PRESENCE_TOKEN)"));
        EditText token = field(settings.token(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setHint(settings.token().isEmpty() ? "not set" : "");
        root.addView(token);

        root.addView(label("Video apps (package names, one per line)"));
        EditText apps = field(settings.appsText(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        apps.setMinLines(4);
        apps.setTypeface(Typeface.MONOSPACE);
        apps.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        root.addView(apps);

        Switch pause = new Switch(this);
        pause.setText("Pause (send nothing)");
        pause.setChecked(settings.paused());
        pause.setPadding(0, dp(12), 0, dp(12));
        root.addView(pause);

        Button save = new Button(this);
        save.setText("Save");
        save.setOnClickListener(v -> {
            settings.save(url.getText().toString(), token.getText().toString(), apps.getText().toString(), pause.isChecked());
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
            showState();
        });
        root.addView(save);

        root.addView(note("A video counts after 20 s of playing; anything shorter than 90 s (Shorts, ads) is left out. "
                + "Paused for a minute counts as stopped."));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // After an update Android sometimes doesn't reconnect the listener on its own.
        if (hasAccess()) NotificationListenerService.requestRebind(new ComponentName(this, WatchService.class));
        handler.post(refresh);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    private void showState() {
        boolean ok = hasAccess();
        access.setText(ok ? "✔ Notification access granted" : "✘ Notification access missing");
        grant.setVisibility(ok ? View.GONE : View.VISIBLE);
        String s = settings.status();
        status.setText(ok ? (s.isEmpty() ? "Waiting for the first check…" : s) : "");
    }

    private boolean hasAccess() {
        String enabled = Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return enabled != null && enabled.contains(new ComponentName(this, WatchService.class).flattenToString());
    }

    private TextView label(String text) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setPadding(0, dp(12), 0, 0);
        return v;
    }

    private TextView note(String text) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setAlpha(0.7f);
        v.setPadding(0, dp(4), 0, 0);
        return v;
    }

    private EditText field(String value, int type) {
        EditText e = new EditText(this);
        e.setInputType(type);
        e.setText(value);
        return e;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
