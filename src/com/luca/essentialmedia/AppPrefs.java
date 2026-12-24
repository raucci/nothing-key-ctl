package com.luca.essentialmedia;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class AppPrefs {
    private static final String PREFS = "essential_media_prefs";
    public static final String ACTION_LOG_UPDATED = "com.luca.essentialmedia.LOG_UPDATED";

    private static final String KEY_DOUBLE_CLICK = "double_click";
    private static final String KEY_SYNC_AMBIENT = "sync_ambient";
    private static final String KEY_PROFILE_GUARD = "profile_guard";
    private static final String KEY_KEEP_AWAKE = "keep_awake";
    private static final String KEY_TARGET_SCANCODE = "target_scancode";
    private static final String KEY_AMBIENT_LEVEL = "ambient_level";
    private static final String KEY_LAST_KEY = "last_key";
    private static final String KEY_LOGS = "logs";
    private static final String KEY_AUTO_REARM = "auto_rearm";
    private static final String KEY_GAME_MUTE_MODE = "game_mute_mode";
    private static final String KEY_GAME_MUTED = "game_muted";
    private static final String KEY_SAVED_MUSIC_VOL = "saved_music_vol";
    private static final String KEY_PAUSED_MEDIA_BY_BTN = "paused_media_by_btn";
    private static final String KEY_PAUSED_MEDIA_PKG = "paused_media_pkg";
    private static final String KEY_REMOTE_TOKEN = "remote_token";
    private static final String KEY_LAN_API_ENABLED = "lan_api_enabled";

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isDoubleClick(Context ctx) {
        return sp(ctx).getBoolean(KEY_DOUBLE_CLICK, false);
    }

    public static void setDoubleClick(Context ctx, boolean val) {
        sp(ctx).edit().putBoolean(KEY_DOUBLE_CLICK, val).apply();
    }

    public static boolean isSyncAmbient(Context ctx) {
        return sp(ctx).getBoolean(KEY_SYNC_AMBIENT, true);
    }

    public static void setSyncAmbient(Context ctx, boolean val) {
        sp(ctx).edit().putBoolean(KEY_SYNC_AMBIENT, val).apply();
    }

    public static boolean isProfileGuardEnabled(Context ctx) {
        return sp(ctx).getBoolean(KEY_PROFILE_GUARD, true);
    }

    public static void setProfileGuardEnabled(Context ctx, boolean val) {
        sp(ctx).edit().putBoolean(KEY_PROFILE_GUARD, val).apply();
    }

    public static boolean isKeepCpuAwake(Context ctx) {
        return sp(ctx).getBoolean(KEY_KEEP_AWAKE, true);
    }

    public static void setKeepCpuAwake(Context ctx, boolean val) {
        sp(ctx).edit().putBoolean(KEY_KEEP_AWAKE, val).apply();
    }

    public static boolean isAutoRearmEnabled(Context ctx) {
        return sp(ctx).getBoolean(KEY_AUTO_REARM, true);
    }

    public static void setAutoRearmEnabled(Context ctx, boolean val) {
        sp(ctx).edit().putBoolean(KEY_AUTO_REARM, val).apply();
    }

    public static boolean isGameMuteModeEnabled(Context ctx) {
        return sp(ctx).getBoolean(KEY_GAME_MUTE_MODE, true);
    }

    public static void setGameMuteModeEnabled(Context ctx, boolean val) {
        sp(ctx).edit().putBoolean(KEY_GAME_MUTE_MODE, val).apply();
    }

    public static boolean isGameMuted(Context ctx) {
        return sp(ctx).getBoolean(KEY_GAME_MUTED, false);
    }

    public static void setGameMuted(Context ctx, boolean val) {
        sp(ctx).edit().putBoolean(KEY_GAME_MUTED, val).apply();
    }

    public static int getSavedMusicVolume(Context ctx) {
        return sp(ctx).getInt(KEY_SAVED_MUSIC_VOL, -1);
    }

    public static void setSavedMusicVolume(Context ctx, int vol) {
        sp(ctx).edit().putInt(KEY_SAVED_MUSIC_VOL, vol).apply();
    }

    public static boolean wasMediaPausedByButton(Context ctx) {
        return sp(ctx).getBoolean(KEY_PAUSED_MEDIA_BY_BTN, false);
    }

    public static String getPausedMediaPkg(Context ctx) {
        return sp(ctx).getString(KEY_PAUSED_MEDIA_PKG, "");
    }

    public static String getOrCreateRemoteToken(Context ctx) {
        String cur = sp(ctx).getString(KEY_REMOTE_TOKEN, "");
        if (cur != null && cur.length() >= 16) return cur;
        byte[] buf = new byte[16];
        new java.security.SecureRandom().nextBytes(buf);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : buf) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        String tok = sb.toString();
        sp(ctx).edit().putString(KEY_REMOTE_TOKEN, tok).apply();
        return tok;
    }

    public static void setRemoteToken(Context ctx, String token) {
        if (token == null) return;
        String t = token.trim();
        if (t.length() >= 16) {
            sp(ctx).edit().putString(KEY_REMOTE_TOKEN, t).apply();
        }
    }

    public static boolean isLanApiEnabled(Context ctx) {
        return sp(ctx).getBoolean(KEY_LAN_API_ENABLED, true);
    }

    public static void setLanApiEnabled(Context ctx, boolean val) {
        sp(ctx).edit().putBoolean(KEY_LAN_API_ENABLED, val).apply();
    }

    public static void setPausedMedia(Context ctx, boolean paused, String pkg) {
        sp(ctx).edit()
            .putBoolean(KEY_PAUSED_MEDIA_BY_BTN, paused)
            .putString(KEY_PAUSED_MEDIA_PKG, paused && pkg != null ? pkg : "")
            .apply();
    }

    public static int getTargetScanCode(Context ctx) {
        return sp(ctx).getInt(KEY_TARGET_SCANCODE, 250);
    }

    public static void setTargetScanCode(Context ctx, int sc) {
        sp(ctx).edit().putInt(KEY_TARGET_SCANCODE, sc).apply();
    }

    public static int getAmbientLevel(Context ctx) {
        return sp(ctx).getInt(KEY_AMBIENT_LEVEL, 20);
    }

    public static void setAmbientLevel(Context ctx, int lv) {
        sp(ctx).edit().putInt(KEY_AMBIENT_LEVEL, Math.max(1, Math.min(20, lv))).apply();
    }

    public static String getLastKey(Context ctx) {
        return sp(ctx).getString(KEY_LAST_KEY, "nenhuma tecla capturada ainda");
    }

    public static void setLastKey(Context ctx, String desc) {
        sp(ctx).edit().putString(KEY_LAST_KEY, desc).apply();
    }

    public static synchronized void appendLog(Context ctx, String msg) {
        android.util.Log.i("EssentialMedia", msg);
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String prev = sp(ctx).getString(KEY_LOGS, "");
        String next = ts + " " + msg + (prev.isEmpty() ? "" : "\n" + prev);
        String[] lines = next.split("\n");
        if (lines.length > 40) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 40; i++) {
                if (i > 0) sb.append('\n');
                sb.append(lines[i]);
            }
            next = sb.toString();
        }
        sp(ctx).edit().putString(KEY_LOGS, next).apply();
        ctx.sendBroadcast(new Intent(ACTION_LOG_UPDATED).setPackage(ctx.getPackageName()));
    }

    public static String getLogs(Context ctx) {
        return sp(ctx).getString(KEY_LOGS, "(sem eventos ainda)");
    }

    public static void clearLogs(Context ctx) {
        sp(ctx).edit().putString(KEY_LOGS, "").apply();
        ctx.sendBroadcast(new Intent(ACTION_LOG_UPDATED).setPackage(ctx.getPackageName()));
    }
}
