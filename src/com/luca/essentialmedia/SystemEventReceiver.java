package com.luca.essentialmedia;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.UserManager;
import android.provider.Settings;
import android.text.TextUtils;

public class SystemEventReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        UserManager um = (UserManager) context.getSystemService(Context.USER_SERVICE);
        if (um != null && !um.isSystemUser()) {
            // Secondary profile (e.g. User 10): cut User 0's playing media via global audio focus
            if (AppPrefs.isProfileGuardEnabled(context)) {
                new Thread(() -> MediaHelper.stealAndDropAudioFocus(context.getApplicationContext())).start();
            }
            return;
        }
        ensureAccessibilityEnabled(context);
        EssentialKeyService.requestSelfArmAsync(context, "boot/unlock");
    }

    public static void ensureAccessibilityEnabled(Context ctx) {
        if (ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        try {
            String target = new ComponentName(ctx, EssentialKeyService.class).flattenToString();
            String current = Settings.Secure.getString(
                ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            );
            if (current == null || !current.contains(target)) {
                String next = TextUtils.isEmpty(current) ? target : current + ":" + target;
                Settings.Secure.putString(
                    ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next
                );
                Settings.Secure.putInt(ctx.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                AppPrefs.appendLog(ctx, "Acessibilidade auto-restaurada");
            }
        } catch (Exception e) {
            AppPrefs.appendLog(ctx, "Auto-acessibilidade err: " + e.getMessage());
        }
    }
}
