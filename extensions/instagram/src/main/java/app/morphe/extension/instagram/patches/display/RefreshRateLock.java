package app.morphe.extension.instagram.patches.display;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.PowerManager;
import android.view.Display;
import android.view.Window;
import android.view.WindowManager;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import app.morphe.extension.instagram.utils.Pref;

/**
 * Asks Android for the highest refresh rate the screen supports while Instagram is in the
 * foreground, so scrolling stays smooth on 90/120/144Hz panels.
 *
 * Only display modes with the same physical resolution as the current one are considered, so the
 * lock never makes the system switch resolution. Battery saver is respected.
 */
public final class RefreshRateLock {
    private static boolean registered;
    // Activities whose window we changed, so turning the setting off can undo it.
    private static final Set<Activity> LOCKED = Collections.newSetFromMap(new WeakHashMap<>());

    private RefreshRateLock() {
    }

    /** Called once from Application.onCreate. */
    public static synchronized void install(Context context) {
        if (registered || context == null) return;

        Context appContext = context.getApplicationContext();
        Application application = appContext instanceof Application
                ? (Application) appContext
                : (context instanceof Application ? (Application) context : null);
        if (application == null) return;

        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle state) {
                sync(activity);
            }

            @Override
            public void onActivityStarted(Activity activity) {
            }

            @Override
            public void onActivityResumed(Activity activity) {
                // Re-checked on every resume, so the switch in settings works without a restart.
                sync(activity);
            }

            @Override
            public void onActivityPaused(Activity activity) {
            }

            @Override
            public void onActivityStopped(Activity activity) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle state) {
            }

            @Override
            public void onActivityDestroyed(Activity activity) {
                LOCKED.remove(activity);
            }
        });
        registered = true;
    }

    private static void sync(Activity activity) {
        try {
            if (activity == null) return;
            Window window = activity.getWindow();
            if (window == null) return;

            boolean wanted = Pref.refreshRateLock() && !isPowerSaveMode(activity);
            if (wanted) {
                lock(activity, window);
            } else if (LOCKED.remove(activity)) {
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.preferredDisplayModeId = 0;
                window.setAttributes(lp);
            }
        } catch (Throwable ignored) {
            // A display quirk must never crash the app.
        }
    }

    private static boolean isPowerSaveMode(Context context) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isPowerSaveMode();
    }

    @SuppressWarnings("deprecation")
    private static void lock(Activity activity, Window window) {
        Display display = android.os.Build.VERSION.SDK_INT >= 30
                ? activity.getDisplay()
                : activity.getWindowManager().getDefaultDisplay();
        if (display == null) return;

        Display.Mode current = display.getMode();
        Display.Mode best = current;
        for (Display.Mode mode : display.getSupportedModes()) {
            if (mode.getPhysicalWidth() != current.getPhysicalWidth()
                    || mode.getPhysicalHeight() != current.getPhysicalHeight()) {
                continue;
            }
            if (mode.getRefreshRate() > best.getRefreshRate()) best = mode;
        }

        WindowManager.LayoutParams lp = window.getAttributes();
        if (best.getModeId() == current.getModeId() || lp.preferredDisplayModeId == best.getModeId()) {
            return;
        }
        lp.preferredDisplayModeId = best.getModeId();
        window.setAttributes(lp);
        LOCKED.add(activity);
    }
}
