/*
 * Copyright (C) 2026 Meloneko
 *
 * Unified diagnostic ring-buffer logger, hook/resource health checker, crash breadcrumb saver,
 * own-PID logcat collector, and privacy-safe exporter for Meloneko patches.
 * Zero disk I/O and negligible overhead when Settings.PIKO_DEBUG is false.
 */
package app.morphe.extension.instagram.diagnostics;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import app.morphe.extension.crimera.sharedPreference.SharedPref;
import app.morphe.extension.instagram.settings.BooleanSetting;
import app.morphe.extension.instagram.settings.Settings;
import app.morphe.extension.instagram.utils.Pref;
import app.morphe.extension.shared.Utils;

public final class MelonekoDiagnostics {
    private static final String TAG = "MeloDiag";
    private static final int MAX_LINES = 3000;
    private static final int CRASH_BREADCRUMBS = 200;
    private static final int ZIP_THRESHOLD_BYTES = 150_000;
    private static final int MAX_CLIPBOARD_CHARS = 16_000;
    private static final int LOGCAT_MAX_LINES = 400;
    private static final String CRASH_FILE_NAME = "meloneko_last_crash.txt";

    private static final String[] KEY_VIEW_IDS = {
            "tab_bar",
            "tab_bar_shadow",
            "layout_container_main",
            "swipe_navigation_container",
            "explore_action_bar",
            "action_bar_container_explore",
            "action_bar_search_hints_text_layout",
            "search_bar_rounded_background",
            "search_bar_field_container",
            "main_feed_action_bar",
            "profile_header_container",
            "direct_inbox_action_bar",
            "reel_viewer_header_container",
            "bottom_sheet_container",
            "layout_container_bottom_sheet",
            "bottom_sheet_content_container",
            "background_dimmer",
            "clips_viewer_view_pager",
            "fragment_container",
    };

    private static final String[] KEY_CLASSES = {
            "app.southstar21.extension.instagram.liquidglass.LiquidGlassNavBarPatch",
            "app.southstar21.extension.instagram.liquidglass.LiquidGlassController",
            "app.southstar21.extension.instagram.liquidglass.LiquidGlassLens",
            "app.southstar21.extension.instagram.liquidglass.HeaderBlurController",
            "app.southstar21.extension.instagram.liquidglass.TouchRouter",
            "app.morphe.extension.instagram.patches.navigation.liquidglass.OverlayGlassController",
            "app.morphe.extension.instagram.patches.navigation.liquidglass.ShareSheetGlass",
            "app.morphe.extension.instagram.patches.navigation.NavigationBarPatch",
    };

    // Short built-in accessibility labels safe to print unredacted.
    private static final Set<String> SAFE_DESC_LABELS = new HashSet<>(Arrays.asList(
            "home", "reels", "message", "messages", "direct", "search",
            "search and explore", "explore", "profile", "create", "camera",
            "activity", "notifications", "saved", "back", "close", "more",
            "more options", "share", "comment", "comments", "like", "likes",
            "menu", "options", "settings"
    ));

    private static final Pattern EMAIL_RE = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern URL_QUERY_RE = Pattern.compile("(https?://[^\\s?]+)\\?[^\\s]+");
    private static final Pattern SECRET_RE = Pattern.compile(
            "(?i)(authorization|cookie|set-cookie|sessionid|csrf(?:token)?|access_token|bearer)\\s*[:=]\\s*(?:bearer\\s+)?[^\\s,;]+");
    private static final Pattern LONG_NUM_RE = Pattern.compile("\\b\\d{10,}\\b");

    private static final String[] RING = new String[MAX_LINES];
    private static int head;
    private static int count;
    private static long lastSnapshotAt;
    private static volatile boolean installed;
    private static volatile boolean lifecycleInstalled;
    private static volatile boolean exporting;
    private static volatile File crashFile;

    private static final Map<String, String> HOOK_HEALTH = new LinkedHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final SimpleDateFormat TIME_FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static final SimpleDateFormat FILE_FMT = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);

    private MelonekoDiagnostics() {
    }

    public static boolean enabled() {
        try {
            return Pref.pikoDebug();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean redactEnabled() {
        try {
            return SharedPref.getBooleanPref(Settings.PIKO_DEBUG_REDACT);
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** Idempotent startup hook: chains crash handler and lifecycle breadcrumbs. */
    public static void install(@Nullable Context ctx) {
        if (ctx == null) ctx = Utils.getContext();
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext();
        if (appCtx == null) appCtx = ctx;
        if (!installed) {
            installed = true;
            try {
                crashFile = new File(appCtx.getFilesDir(), CRASH_FILE_NAME);
                final Context finalCtx = appCtx;
                final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
                Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
                    try {
                        saveCrashReport(finalCtx, thread, throwable);
                    } catch (Throwable ignored) {
                    }
                    if (prev != null) prev.uncaughtException(thread, throwable);
                });
            } catch (Throwable ignored) {
            }
        }
        if (!lifecycleInstalled && appCtx instanceof Application) {
            lifecycleInstalled = true;
            try {
                ((Application) appCtx).registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                    @Override
                    public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle state) {
                        logLife("created", activity);
                    }

                    @Override
                    public void onActivityResumed(@NonNull Activity activity) {
                        logLife("resumed", activity);
                    }

                    @Override
                    public void onActivityPaused(@NonNull Activity activity) {
                        logLife("paused", activity);
                    }

                    @Override
                    public void onActivityDestroyed(@NonNull Activity activity) {
                        logLife("destroyed", activity);
                    }

                    @Override public void onActivityStarted(@NonNull Activity activity) {}
                    @Override public void onActivityStopped(@NonNull Activity activity) {}
                    @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {}
                });
            } catch (Throwable ignored) {
            }
        }
    }

    private static void logLife(String state, Activity activity) {
        if (!enabled() || activity == null) return;
        String name = activity.getClass().getName();
        if (!name.startsWith("com.instagram.")) return;
        record("LIFE", state + " " + activity.getClass().getSimpleName());
    }

    public static void log(@NonNull String tag, @NonNull String message) {
        if (!enabled()) return;
        record(tag, message);
    }

    public static void error(@NonNull String tag, @NonNull String message, @Nullable Throwable t) {
        if (!enabled()) return;
        record(tag, message + " | EX: " + (t == null ? "null" : Log.getStackTraceString(t)));
    }

    /** Records hook/resource status regardless of verbose toggle (tiny bounded map). */
    public static void recordHook(@NonNull String name, boolean ok, @Nullable String detail) {
        try {
            String value = (ok ? "OK" : "FAIL") + (detail == null || detail.isEmpty() ? "" : " (" + detail + ")");
            synchronized (HOOK_HEALTH) {
                HOOK_HEALTH.put(name, value);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void record(@NonNull String tag, @NonNull String message) {
        try {
            long up = SystemClock.uptimeMillis();
            String wall;
            synchronized (TIME_FMT) {
                wall = TIME_FMT.format(new Date());
            }
            String safe = redactEnabled() ? redact(message) : message;
            String thread = Thread.currentThread().getName();
            String line = wall + " [+" + up + "ms] [" + thread + "] " + tag + ": " + safe;
            synchronized (RING) {
                RING[head] = line;
                head = (head + 1) % MAX_LINES;
                if (count < MAX_LINES) count++;
            }
            Log.d(TAG, line);
        } catch (Throwable ignored) {
        }
    }

    public static String redact(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String out = raw;
        out = SECRET_RE.matcher(out).replaceAll("$1=<redacted>");
        out = URL_QUERY_RE.matcher(out).replaceAll("$1?<redacted>");
        out = EMAIL_RE.matcher(out).replaceAll("<email>");
        out = LONG_NUM_RE.matcher(out).replaceAll("<id>");
        return out;
    }

    private static String safeDesc(@Nullable CharSequence desc) {
        if (desc == null || desc.length() == 0) return "";
        String clean = desc.toString().replace('\n', ' ').trim();
        if (!redactEnabled()) return clean;
        String lower = clean.toLowerCase(Locale.US);
        if (SAFE_DESC_LABELS.contains(lower)
                || lower.startsWith("profile,")
                || lower.startsWith("message,")
                || lower.startsWith("notifications,")) {
            // Strip any embedded numeric counters/usernames only if long.
            return clean.length() <= 40 ? clean : "<label:" + clean.length() + ">";
        }
        return "<redacted:" + clean.length() + ">";
    }

    public static void dumpTabBar(@NonNull String reason, @Nullable View bar) {
        if (!enabled() || bar == null) return;
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("reason=").append(reason).append(" bar=").append(brief(bar));
            if (bar instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) bar;
                sb.append(" children=").append(g.getChildCount());
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    sb.append("\n    [").append(i).append("] ").append(brief(c))
                            .append(" sel=").append(c.isSelected())
                            .append(" act=").append(c.isActivated())
                            .append(" en=").append(c.isEnabled())
                            .append(" clk=").append(c.isClickable())
                            .append(" lclk=").append(c.isLongClickable())
                            .append(" hasClick=").append(c.hasOnClickListeners())
                            .append(" sx=").append(fmt(c.getScaleX()))
                            .append(" sy=").append(fmt(c.getScaleY()));
                }
            }
            record("TAB_BAR", sb.toString());
        } catch (Throwable t) {
            record("TAB_BAR", "dump failed: " + t);
        }
    }

    public static void scheduleSnapshot(@Nullable View anyView, @NonNull String trigger) {
        if (!enabled() || anyView == null) return;
        final long now = SystemClock.uptimeMillis();
        if (now - lastSnapshotAt < 250L) return;
        lastSnapshotAt = now;
        final View root = anyView.getRootView();
        final Activity activity = unwrapActivity(anyView.getContext());
        final int[] delays = {150, 800, 2500};
        for (int delay : delays) {
            final long scheduledAt = SystemClock.uptimeMillis();
            MAIN.postDelayed(() -> {
                if (!enabled()) return;
                long actual = SystemClock.uptimeMillis() - scheduledAt;
                record("WATCHDOG", "trigger=" + trigger + " expected=" + delay + "ms actual=" + actual + "ms"
                        + " focus=" + (root != null && root.hasWindowFocus()));
                if (delay >= 800 && root != null) {
                    dumpUiSnapshot(root, activity, trigger + "@" + delay + "ms");
                }
            }, delay);
        }
    }

    private static void dumpUiSnapshot(@NonNull View root, @Nullable Activity activity, @NonNull String label) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("snapshot=").append(label)
                    .append(" root=").append(brief(root))
                    .append(" attached=").append(root.isAttachedToWindow())
                    .append(" focus=").append(root.hasWindowFocus());
            if (activity != null && activity.getWindow() != null) {
                Window.Callback cb = activity.getWindow().getCallback();
                sb.append("\n  window.callback=").append(cb == null ? "null" : cb.getClass().getName());
                if (cb != null && java.lang.reflect.Proxy.isProxyClass(cb.getClass())) {
                    Object handler = java.lang.reflect.Proxy.getInvocationHandler(cb);
                    sb.append(" handler=").append(handler == null ? "null" : handler.getClass().getName());
                }
            }
            Resources res = root.getResources();
            String pkg = root.getContext().getPackageName();
            sb.append("\n  keyViews:");
            for (String name : KEY_VIEW_IDS) {
                int id = resolveId(res, pkg, name);
                if (id == 0) continue;
                View v = root.findViewById(id);
                if (v == null) continue;
                sb.append("\n    ").append(name).append(": ").append(brief(v))
                        .append(" shown=").append(v.isShown())
                        .append(" reqLayout=").append(v.isLayoutRequested());
            }
            int cx = root.getWidth() / 2;
            int cy = root.getHeight() / 2;
            if (cx > 0 && cy > 0) {
                sb.append("\n  centerHits(").append(cx).append(',').append(cy).append("):");
                int[] hits = {0};
                collectHits(root, cx, cy, 0, hits, sb);
            }
            record("SNAPSHOT", sb.toString());
            int barId = resolveId(res, pkg, "tab_bar");
            View bar = barId == 0 ? null : root.findViewById(barId);
            if (bar != null) dumpTabBar(label, bar);
        } catch (Throwable t) {
            record("SNAPSHOT", "failed: " + t);
        }
    }

    private static void collectHits(View v, int x, int y, int depth, int[] countOut, StringBuilder sb) {
        if (countOut[0] >= 18 || depth > 14 || v == null || v.getVisibility() != View.VISIBLE) return;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        if (x < loc[0] || y < loc[1] || x >= loc[0] + v.getWidth() || y >= loc[1] + v.getHeight()) return;
        if (v.isClickable() || v.isLongClickable() || (v.getAlpha() > 0f && v.getBackground() != null) || depth <= 3) {
            countOut[0]++;
            sb.append("\n    d=").append(depth).append(' ').append(brief(v))
                    .append(" clk=").append(v.isClickable())
                    .append(" lclk=").append(v.isLongClickable())
                    .append(" bg=").append(v.getBackground() == null ? "null" : v.getBackground().getClass().getSimpleName());
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                collectHits(g.getChildAt(i), x, y, depth + 1, countOut, sb);
            }
        }
    }

    public static String brief(@Nullable View v) {
        if (v == null) return "null";
        String idName = "-";
        int id = v.getId();
        if (id != View.NO_ID && id != 0) {
            try {
                idName = v.getResources().getResourceEntryName(id);
            } catch (Throwable ignored) {
                idName = "0x" + Integer.toHexString(id);
            }
        }
        String desc = safeDesc(v.getContentDescription());
        String vis = v.getVisibility() == View.VISIBLE ? "V"
                : v.getVisibility() == View.INVISIBLE ? "I" : "G";
        StringBuilder sb = new StringBuilder();
        sb.append(v.getClass().getSimpleName()).append('#').append(idName);
        if (!desc.isEmpty()) sb.append("(\"").append(desc).append("\")");
        sb.append(" [").append(vis)
                .append(" a=").append(fmt(v.getAlpha()))
                .append(' ').append(v.getLeft()).append(',').append(v.getTop())
                .append('-').append(v.getRight()).append(',').append(v.getBottom())
                .append(" t=").append(fmt(v.getTranslationX())).append(',').append(fmt(v.getTranslationY()))
                .append(']');
        return sb.toString();
    }

    private static String fmt(float f) {
        return Math.abs(f - Math.round(f)) < 0.05f
                ? Integer.toString(Math.round(f))
                : String.format(Locale.US, "%.2f", f);
    }

    private static int resolveId(Resources res, String pkg, String name) {
        int id = res.getIdentifier(name, "id", pkg);
        return id != 0 ? id : res.getIdentifier(name, "id", "com.instagram.android");
    }

    @Nullable
    private static Activity unwrapActivity(@Nullable Context ctx) {
        for (int i = 0; i < 10 && ctx instanceof ContextWrapper; i++) {
            if (ctx instanceof Activity) return (Activity) ctx;
            ctx = ((ContextWrapper) ctx).getBaseContext();
        }
        return ctx instanceof Activity ? (Activity) ctx : null;
    }

    private static void saveCrashReport(@NonNull Context ctx, @NonNull Thread thread, @NonNull Throwable t) {
        File target = crashFile != null ? crashFile : new File(ctx.getFilesDir(), CRASH_FILE_NAME);
        StringBuilder sb = new StringBuilder();
        sb.append("=== Meloneko Last Crash ===\n");
        sb.append("Time: ").append(new Date()).append('\n');
        sb.append("Thread: ").append(thread.getName()).append('\n');
        appendDeviceHeader(sb, ctx);
        sb.append("\n--- Stack Trace ---\n");
        String stack = Log.getStackTraceString(t);
        sb.append(redactEnabled() ? redact(stack) : stack).append('\n');
        sb.append("\n--- Last ").append(CRASH_BREADCRUMBS).append(" Events ---\n");
        appendRecentEvents(sb, CRASH_BREADCRUMBS);
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    private static String readLastCrash(@Nullable Context ctx) {
        if (ctx == null) return "(none)";
        File target = crashFile != null ? crashFile : new File(ctx.getFilesDir(), CRASH_FILE_NAME);
        if (!target.exists()) return "(none)";
        try (FileInputStream in = new FileInputStream(target);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "(failed to read: " + t.getMessage() + ")";
        }
    }

    private static String readOwnLogcat() {
        ProcessBuilder pb = new ProcessBuilder(
                "logcat", "-d", "-t", Integer.toString(LOGCAT_MAX_LINES),
                "--pid=" + android.os.Process.myPid(), "-v", "time");
        java.lang.Process proc = null;
        try {
            proc = pb.redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                int lines = 0;
                while ((line = reader.readLine()) != null && lines < LOGCAT_MAX_LINES) {
                    sb.append(redactEnabled() ? redact(line) : line).append('\n');
                    lines++;
                }
            }
            proc.waitFor(2500L, TimeUnit.MILLISECONDS);
            return sb.length() == 0 ? "(empty)" : sb.toString();
        } catch (Throwable t) {
            return "(unavailable: " + t.getMessage() + ")";
        } finally {
            if (proc != null) {
                try {
                    proc.destroyForcibly();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void appendDeviceHeader(StringBuilder sb, @Nullable Context ctx) {
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ')
                .append(Build.BRAND).append(' ').append(Build.MODEL)
                .append(" | Android ").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        if (ctx == null) return;
        try {
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            boolean dark = (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            float hz = 0f;
            try {
                WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
                Display d = wm != null ? wm.getDefaultDisplay() : null;
                if (d != null) hz = d.getRefreshRate();
            } catch (Throwable ignored) {
            }
            sb.append("Display: ").append(dm.widthPixels).append('x').append(dm.heightPixels)
                    .append(" density=").append(dm.density)
                    .append(" hz=").append(Math.round(hz))
                    .append(" dark=").append(dark).append('\n');
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            long versionCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? pi.getLongVersionCode()
                    : pi.versionCode;
            sb.append("App: ").append(ctx.getPackageName()).append(' ')
                    .append(pi.versionName).append(" (").append(versionCode).append(")\n");
        } catch (Throwable ignored) {
        }
    }

    private static String buildSummary(@Nullable Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== Meloneko Diagnostics Summary ===\n");
        sb.append("Time: ").append(new Date()).append('\n');
        sb.append("Redact: ").append(redactEnabled()).append('\n');
        appendDeviceHeader(sb, ctx);
        sb.append("\n--- Melo Settings ---\n");
        appendBool(sb, Settings.PIKO_DEBUG);
        appendBool(sb, Settings.PIKO_DEBUG_REDACT);
        appendBool(sb, Settings.GLASS_NAVIGATION_BAR);
        appendBool(sb, Settings.GLASS_EFFECTS);
        appendBool(sb, Settings.GLASS_SOLID);
        appendBool(sb, Settings.GLASS_EXTEND_CONTENT);
        appendBool(sb, Settings.GLASS_EXPLORE_SEARCH);
        appendBool(sb, Settings.GLASS_EXTRA_HEADERS);
        appendBool(sb, Settings.GLASS_OTHER_SHEETS);
        appendBool(sb, Settings.GLASS_MODAL_SHEETS);
        appendBool(sb, Settings.GLASS_SHARE_MENU);
        appendBool(sb, Settings.GLASS_COMMENTS);
        appendBool(sb, Settings.GLASS_DM_THREAD);
        appendBool(sb, Settings.GLASS_STORY_BAR);
        appendBool(sb, Settings.GLASS_FEED_PILLS);
        appendBool(sb, Settings.HIDE_META_AI);
        appendBool(sb, Settings.DISABLE_EXPLORE);
        appendBool(sb, Settings.REMOVE_EMPTY_BOTTOM_SPACE);
        appendBool(sb, Settings.ROUNDED_POST_CORNERS);
        appendBool(sb, Settings.ROUNDED_STORY_CORNERS);
        appendBool(sb, Settings.ROUNDED_REEL_CORNERS);
        try {
            sb.append("  ").append(Settings.NAVIGATION_TABS.key).append('=')
                    .append(SharedPref.getStringPref(Settings.NAVIGATION_TABS)).append('\n');
        } catch (Throwable ignored) {
        }
        appendSs21Settings(sb);
        return sb.toString();
    }

    private static void appendBool(StringBuilder sb, BooleanSetting s) {
        try {
            sb.append("  ").append(s.key).append('=').append(SharedPref.getBooleanPref(s)).append('\n');
        } catch (Throwable ignored) {
        }
    }

    private static void appendSs21Settings(StringBuilder sb) {
        sb.append("\n--- Liquid Glass Engine Settings ---\n");
        String[] fields = {
                "SOLID", "SOUTHSTAR21_STYLE", "EXTEND_CONTENT", "SHRINK_ON_SCROLL",
                "SCROLL_ACTION", "SWITCH_AFTER_GLIDE", "BLUR_VIDEOS", "HEADER_BLUR",
                "GLASS_HEADER_BUTTONS", "WHITE_HEADER_TITLE", "REELS_BLUR",
                "REELS_FROSTED_STRIP", "REELS_FULL_SCREEN", "REELS_CLEAR_GLASS",
                "REELS_GLASS_SEEK", "FROSTED_EDGES", "BOTTOM_BLUR",
                "GLASS_SHARE_MENU", "GLASS_COMMENTS", "GLASS_CHATS"
        };
        try {
            Class<?> cls = Class.forName("app.southstar21.extension.instagram.liquidglass.LiquidGlassNavBarPatch");
            for (String name : fields) {
                try {
                    Field f = cls.getDeclaredField(name);
                    f.setAccessible(true);
                    Object setting = f.get(null);
                    if (setting == null) continue;
                    Object val = setting.getClass().getMethod("get").invoke(setting);
                    sb.append("  ").append(name).append('=').append(val).append('\n');
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            sb.append("  (unavailable: ").append(t.getMessage()).append(")\n");
        }
    }

    public static String buildHookHealthReport(@Nullable Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== Hook & Resource Health ===\n");
        int ok = 0, fail = 0;
        if (ctx != null) {
            Resources res = ctx.getResources();
            String pkg = ctx.getPackageName();
            sb.append("\n[Resource IDs]\n");
            for (String name : KEY_VIEW_IDS) {
                int id = resolveId(res, pkg, name);
                if (id != 0) ok++; else fail++;
                sb.append(id != 0 ? "  [OK] " : "  [MISSING] ").append(name)
                        .append(id != 0 ? " (0x" + Integer.toHexString(id) + ")" : "").append('\n');
            }
        }
        sb.append("\n[Core Classes]\n");
        for (String clsName : KEY_CLASSES) {
            String shortName = clsName.substring(clsName.lastIndexOf('.') + 1);
            boolean present;
            try {
                Class.forName(clsName);
                present = true;
            } catch (Throwable ignored) {
                present = false;
            }
            if (present) ok++; else fail++;
            sb.append(present ? "  [OK] " : "  [MISSING] ").append(shortName)
                    .append(" (").append(clsName).append(")\n");
        }
        synchronized (HOOK_HEALTH) {
            if (!HOOK_HEALTH.isEmpty()) {
                sb.append("\n[Runtime Hooks]\n");
                for (Map.Entry<String, String> e : HOOK_HEALTH.entrySet()) {
                    sb.append("  ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
                }
            }
        }
        sb.append("\nSummary: ").append(ok).append(" OK, ").append(fail).append(" missing\n");
        return sb.toString();
    }

    public static void showHookHealthDialog(@Nullable Context ctx) {
        if (ctx == null) return;
        try {
            String report = buildHookHealthReport(ctx);
            TextView tv = new TextView(ctx);
            int pad = Math.round(16 * ctx.getResources().getDisplayMetrics().density);
            tv.setPadding(pad, pad, pad, pad);
            tv.setText(report);
            tv.setTextSize(12f);
            tv.setTypeface(android.graphics.Typeface.MONOSPACE);
            tv.setTextIsSelectable(true);
            ScrollView scroll = new ScrollView(ctx);
            scroll.addView(tv);
            new AlertDialog.Builder(ctx)
                    .setTitle("Hook & resource health")
                    .setView(scroll)
                    .setPositiveButton("Copy", (d, w) -> {
                        try {
                            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(ClipData.newPlainText("Meloneko Hook Health", report));
                                Utils.showToastShort("Copied hook health report");
                            }
                        } catch (Throwable ignored) {
                        }
                    })
                    .setNegativeButton("Close", null)
                    .show();
        } catch (Throwable t) {
            Utils.showToastShort("Health check failed: " + t.getMessage());
        }
    }

    private static void appendRecentEvents(StringBuilder sb, int limit) {
        synchronized (RING) {
            int total = Math.min(count, limit);
            int start = count < MAX_LINES
                    ? Math.max(0, count - total)
                    : (head - total + MAX_LINES) % MAX_LINES;
            for (int i = 0; i < total; i++) {
                String line = RING[(start + i) % MAX_LINES];
                if (line != null) sb.append(line).append('\n');
            }
        }
    }

    private static String buildEvents() {
        StringBuilder sb = new StringBuilder();
        synchronized (RING) {
            sb.append("=== Events (").append(count).append('/').append(MAX_LINES).append(") ===\n");
            int total = Math.min(count, MAX_LINES);
            int start = count < MAX_LINES
                    ? Math.max(0, count - total)
                    : (head - total + MAX_LINES) % MAX_LINES;
            for (int i = 0; i < total; i++) {
                String line = RING[(start + i) % MAX_LINES];
                if (line != null) sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    public static void export(@Nullable Context ctx) {
        final Context target = ctx != null ? ctx : Utils.getContext();
        if (target == null || exporting) return;
        exporting = true;
        Utils.showToastShort("Collecting diagnostics...");
        new Thread(() -> {
            try {
                String summary = buildSummary(target);
                String hooks = buildHookHealthReport(target);
                String events = buildEvents();
                String logcat = readOwnLogcat();
                String lastCrash = readLastCrash(target);

                String combined = summary + "\n" + hooks + "\n" + events
                        + "\n=== Last Crash ===\n" + lastCrash
                        + "\n=== Own-PID Logcat ===\n" + logcat;
                byte[] txtBytes = combined.getBytes(StandardCharsets.UTF_8);

                String stamp;
                synchronized (FILE_FMT) {
                    stamp = FILE_FMT.format(new Date());
                }
                boolean asZip = txtBytes.length > ZIP_THRESHOLD_BYTES;
                String fileName = "meloneko_debug_" + stamp + (asZip ? ".zip" : ".txt");
                String mime = asZip ? "application/zip" : "text/plain";
                byte[] payload = asZip ? packZip(summary, hooks, events, logcat, lastCrash) : txtBytes;

                boolean saved = saveToDownloads(target, fileName, mime, payload);
                final String clipText = summary.length() > MAX_CLIPBOARD_CHARS
                        ? summary.substring(0, MAX_CLIPBOARD_CHARS)
                        : summary;
                final String msg = saved
                        ? "Saved Downloads/" + fileName + " (summary copied)"
                        : "Export failed to save; summary copied";
                MAIN.post(() -> {
                    try {
                        ClipboardManager cm = (ClipboardManager) target.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("Meloneko Diagnostics", clipText));
                        }
                    } catch (Throwable ignored) {
                    }
                    Utils.showToastShort(msg);
                });
            } catch (Throwable t) {
                Log.e(TAG, "export failed", t);
                MAIN.post(() -> Utils.showToastShort("Export failed: " + t.getMessage()));
            } finally {
                exporting = false;
            }
        }, "meloneko-diag-export").start();
    }

    private static byte[] packZip(String summary, String hooks, String events, String logcat, String lastCrash)
            throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            writeZipEntry(zos, "summary.txt", summary);
            writeZipEntry(zos, "hooks.txt", hooks);
            writeZipEntry(zos, "events.txt", events);
            writeZipEntry(zos, "last_crash.txt", lastCrash);
            writeZipEntry(zos, "logcat.txt", logcat);
        }
        return baos.toByteArray();
    }

    private static void writeZipEntry(ZipOutputStream zos, String name, String content) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static boolean saveToDownloads(Context ctx, String fileName, String mime, byte[] bytes) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            values.put(MediaStore.Downloads.MIME_TYPE, mime);
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) return false;
            try (OutputStream out = cr.openOutputStream(uri)) {
                if (out == null) return false;
                out.write(bytes);
                return true;
            }
        }
        File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (!dir.exists()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        try (FileOutputStream out = new FileOutputStream(new File(dir, fileName))) {
            out.write(bytes);
            return true;
        }
    }
}
