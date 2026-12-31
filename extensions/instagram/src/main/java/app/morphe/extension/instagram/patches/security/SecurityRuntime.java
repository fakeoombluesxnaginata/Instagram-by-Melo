package app.morphe.extension.instagram.patches.security;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import app.morphe.extension.instagram.settings.SettingsStatus;
import app.morphe.extension.instagram.utils.Pref;

/**
 * Runtime half of the privacy shield: removes FLAG_SECURE from Instagram windows and starts the
 * cache cleaner. Installed once from Application.onCreate.
 */
public final class SecurityRuntime {
    private static boolean registered;
    private static final Set<Activity> WATCHED = Collections.newSetFromMap(new WeakHashMap<>());

    private SecurityRuntime() {
    }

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
                unlockScreenshots(activity);
            }

            @Override
            public void onActivityStarted(Activity activity) {
                unlockScreenshots(activity);
            }

            @Override
            public void onActivityResumed(Activity activity) {
                unlockScreenshots(activity);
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
                WATCHED.remove(activity);
            }
        });
        registered = true;

        CacheCleaner.scheduleIfEnabled(application);
    }

    private static boolean unlockEnabled() {
        return SettingsStatus.unlockFlagSecure && Pref.unlockFlagSecure();
    }

    private static void unlockScreenshots(Activity activity) {
        try {
            if (activity == null || !unlockEnabled()) return;
            final Window window = activity.getWindow();
            if (window == null) return;

            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE);

            // Instagram can set the flag again after the screen is shown (view-once media, for
            // example), so also check before every frame.
            if (WATCHED.add(activity)) {
                View decor = window.getDecorView();
                decor.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        if ((window.getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0
                                && unlockEnabled()) {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
                        }
                        return true;
                    }
                });
            }
        } catch (Throwable ignored) {
            // A window quirk must never crash the app.
        }
    }
}
