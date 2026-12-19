package de.mikubeam.phonepresence;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.Toast;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.color.MaterialColors;

import java.text.DateFormat;
import java.util.Date;

/** Small things both screens need. */
final class Ui {
    private Ui() {}

    /**
     * Draws behind the status and navigation bar (Android 15+ does so anyway) and keeps the
     * content clear of them: the top bar below the status bar, the list above the navigation bar.
     */
    static void edgeToEdge(Activity activity, View root, View scroll) {
        WindowCompat.setDecorFitsSystemWindows(activity.getWindow(), false);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, 0);
            scroll.setPadding(scroll.getPaddingLeft(), scroll.getPaddingTop(), scroll.getPaddingRight(), bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    /** A color of the theme, e.g. com.google.android.material.R.attr.colorPrimary. */
    static int color(View view, int attr) {
        return MaterialColors.getColor(view, attr);
    }

    /** "just now", "40 s ago", "5 min ago", else the time of day. */
    static String ago(long when) {
        long s = (System.currentTimeMillis() - when) / 1000;
        if (s < 10) return "just now";
        if (s < 60) return s + " s ago";
        if (s < 3600) return (s / 60) + " min ago";
        return "at " + DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(when));
    }

    /** Position in a video: "4:05", "1:02:09". */
    static String clock(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long sec = s % 60;
        return h > 0 ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", h, m, sec)
                : String.format(java.util.Locale.ROOT, "%d:%02d", m, sec);
    }

    static void open(Activity activity, Intent intent) {
        try {
            activity.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(activity, "This phone has no such settings page", Toast.LENGTH_SHORT).show();
        }
    }

    static void openLink(Activity activity, String url) {
        open(activity, new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
    }
}
