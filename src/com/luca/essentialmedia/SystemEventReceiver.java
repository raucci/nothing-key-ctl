package com.luca.essentialmedia;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.UserManager;

public class SystemEventReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        UserManager um = (UserManager) context.getSystemService(Context.USER_SERVICE);
        if (um != null && !um.isSystemUser()) {
            // Secondary profile (e.g. User 10): cut User 0's playing media via global audio focus
            if (AppPrefs.isProfileGuardEnabled(context)) {
                new Thread(() -> MediaHelper.stealAndDropAudioFocus(context.getApplicationContext())).start();
            }
        }
    }
}
