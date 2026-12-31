package app.morphe.extension.instagram.patches.security;

import android.content.Context;

import java.io.File;

import app.morphe.extension.instagram.settings.SettingsStatus;
import app.morphe.extension.instagram.utils.Pref;

/**
 * Once per app start, a few seconds after launch, deletes cache files older than a day when the
 * cache has grown past a size limit. Recent files are kept so playback and images in use are safe.
 */
final class CacheCleaner {
    private static final long SIZE_LIMIT_BYTES = 512L * 1024 * 1024;
    private static final long MIN_AGE_MS = 24L * 60 * 60 * 1000;
    private static final long START_DELAY_MS = 8_000L;

    private CacheCleaner() {
    }

    static void scheduleIfEnabled(final Context context) {
        if (!SettingsStatus.autoCacheCleaner) return;

        Thread thread = new Thread(() -> {
            try {
                Thread.sleep(START_DELAY_MS);
                if (!Pref.autoCacheCleaner()) return;

                File internal = context.getCacheDir();
                File external = context.getExternalCacheDir();
                if (size(internal) + size(external) < SIZE_LIMIT_BYTES) return;

                long cutoff = System.currentTimeMillis() - MIN_AGE_MS;
                deleteOldFiles(internal, cutoff);
                deleteOldFiles(external, cutoff);
            } catch (Throwable ignored) {
                // Cleaning is best effort.
            }
        }, "ig-cache-cleaner");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private static long size(File file) {
        if (file == null || !file.exists()) return 0L;
        if (file.isFile()) return file.length();
        long total = 0L;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) total += size(child);
        }
        return total;
    }

    private static void deleteOldFiles(File dir, long cutoff) {
        if (dir == null || !dir.isDirectory()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                deleteOldFiles(child, cutoff);
            } else if (child.lastModified() < cutoff) {
                //noinspection ResultOfMethodCallIgnored
                child.delete();
            }
        }
    }
}
