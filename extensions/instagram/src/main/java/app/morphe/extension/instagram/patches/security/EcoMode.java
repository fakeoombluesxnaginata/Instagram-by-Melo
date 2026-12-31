package app.morphe.extension.instagram.patches.security;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.os.BatteryManager;
import android.os.SystemClock;

import app.morphe.extension.crimera.PikoUtils;

/** Decides whether the phone is in a state where Instagram should skip non-essential uploads. */
public final class EcoMode {
    private static final long CACHE_MS = 60_000L;
    private static long checkedAt = -CACHE_MS;
    private static boolean active;

    private EcoMode() {
    }

    /** True on low battery (20% or less, not charging) or on a metered connection. Cached for a minute. */
    public static synchronized boolean isActive() {
        long now = SystemClock.elapsedRealtime();
        if (now - checkedAt < CACHE_MS) return active;
        checkedAt = now;
        active = compute();
        return active;
    }

    private static boolean compute() {
        try {
            Context context = PikoUtils.getContext();
            if (context == null) return false;

            Intent battery = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL;
                if (level >= 0 && scale > 0 && !charging && (level * 100f) / scale <= 20f) return true;
            }

            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            return cm != null && cm.isActiveNetworkMetered();
        } catch (Throwable ignored) {
            return false;
        }
    }
}
