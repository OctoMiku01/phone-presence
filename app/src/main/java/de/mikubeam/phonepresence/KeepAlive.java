package de.mikubeam.phonepresence;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings.Secure;
import android.service.notification.NotificationListenerService;

/**
 * Keeps WatchService connected. Android binds a notification listener by itself, but phones that
 * clean up hard (Xiaomi's "SwipeUpClean" when the recent apps are cleared, a boot without autostart)
 * can leave it unbound until the app is opened again. So:
 * - after a reboot or an update of the app (Boot receiver) and
 * - every 15 minutes (Job, survives reboots)
 * it asks Android to bind the listener again if it isn't connected.
 */
public final class KeepAlive {
    private static final int JOB_ID = 1;
    private static final long EVERY_MS = 15 * 60_000;

    private KeepAlive() {}

    /** Whether the user has given the app notification access (without it there is nothing to bind). */
    public static boolean hasAccess(Context context) {
        String enabled = Secure.getString(context.getContentResolver(), "enabled_notification_listeners");
        return enabled != null && enabled.contains(new ComponentName(context, WatchService.class).flattenToString());
    }

    /** Binds the listener again unless it runs; plans the regular check. */
    public static void ensure(Context context) {
        schedule(context);
        if (!WatchService.connected && hasAccess(context)) {
            NotificationListenerService.requestRebind(new ComponentName(context, WatchService.class));
        }
    }

    private static void schedule(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs == null || jobs.getPendingJob(JOB_ID) != null) return;
        jobs.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(context, Check.class))
                .setPeriodic(EVERY_MS)
                .setPersisted(true)
                .build());
    }

    /** After a reboot and after the app was updated. */
    public static final class Boot extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            ensure(context);
        }
    }

    /** The regular check. */
    public static final class Check extends JobService {
        @Override
        public boolean onStartJob(JobParameters params) {
            ensure(this);
            return false;
        }

        @Override
        public boolean onStopJob(JobParameters params) {
            return false;
        }
    }
}
