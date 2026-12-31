package app.morphe.extension.instagram.patches.security;

import app.morphe.extension.instagram.settings.SettingsStatus;
import app.morphe.extension.instagram.utils.Pref;

/** Request-path rules for the privacy shield, called from Links.interceptUri. */
public final class PrivacyShield {
    private PrivacyShield() {
    }

    /** @param lowerPath the request path, already lower-cased */
    public static boolean shouldBlock(String lowerPath) {
        if (lowerPath.contains("blend/visit")) {
            return SettingsStatus.blockBlendVisit && Pref.blockBlendVisit();
        }
        if (lowerPath.contains("crash_report") || lowerPath.contains("mobile_diagnostics")) {
            return SettingsStatus.blockCrashDiagnostics && Pref.blockCrashDiagnostics();
        }
        if (lowerPath.contains("logging_client_events") || lowerPath.contains("app_rating_prompt")) {
            return SettingsStatus.autoEcoMode && Pref.autoEcoMode() && EcoMode.isActive();
        }
        return false;
    }
}
