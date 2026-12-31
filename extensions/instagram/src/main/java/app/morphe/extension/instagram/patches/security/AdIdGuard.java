package app.morphe.extension.instagram.patches.security;

import app.morphe.extension.instagram.settings.SettingsStatus;
import app.morphe.extension.instagram.utils.Pref;

/** Gives Instagram the same answer Google gives when a user resets or opts out of the advertising ID. */
public final class AdIdGuard {
    private static final String ZERO_ID = "00000000-0000-0000-0000-000000000000";

    private AdIdGuard() {
    }

    public static boolean shouldSuppress() {
        try {
            return SettingsStatus.zeroAdId && Pref.zeroAdId();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** AdvertisingIdClient.Info(zero id, limitAdTracking = true), built by reflection to avoid a compile dependency. */
    public static Object zeroInfo(Class<?> infoClass) {
        try {
            return infoClass.getConstructor(String.class, boolean.class).newInstance(ZERO_ID, true);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
