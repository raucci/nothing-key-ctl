package com.luca.essentialmedia;

import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class EssentialKeyService extends AccessibilityService {

    private static final String CHANNEL_ID = "essential_media_bg";
    private static final int NOTIF_ID = 101;
    private static volatile EssentialKeyService instance;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private long lastPressTimeMs = 0L;
    private long lastTriggerElapsedMs = 0L;
    private boolean userReceiverRegistered = false;
    private volatile boolean logWatcherRunning = false;
    private Process logcatProc;
    private Thread logcatThread;

    private final BroadcastReceiver userSwitchReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String act = intent != null ? intent.getAction() : "";
            AppPrefs.appendLog(context, "UserEvt: " + act);
            if (Intent.ACTION_USER_BACKGROUND.equals(act) && AppPrefs.isProfileGuardEnabled(context)) {
                MediaHelper.pauseAll(context);
                AppPrefs.appendLog(context, "Perfil em background -> midia pausada");
            }
        }
    };

    public static boolean isRunning() {
        return instance != null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        startKeepAliveForeground();
        registerUserReceiver();
        startScreenOffLogWatcher();
        AppPrefs.appendLog(this, "AccessibilityService conectado (v1.1)");
    }

    private void startKeepAliveForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "EssentialMedia Ativo", NotificationManager.IMPORTANCE_MIN
            );
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);
        Notification n = nb
            .setContentTitle("EssentialMedia ativo")
            .setContentText("Botao AI -> Play/Pause + ULT WEAR")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .setOngoing(true)
            .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            AppPrefs.appendLog(this, "FGS err: " + e.getMessage());
        }
    }

    private void registerUserReceiver() {
        if (userReceiverRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_USER_BACKGROUND);
        filter.addAction(Intent.ACTION_USER_FOREGROUND);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(userSwitchReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(userSwitchReceiver, filter);
        }
        userReceiverRegistered = true;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        instance = null;
        stopScreenOffLogWatcher();
        if (userReceiverRegistered) {
            try {
                unregisterReceiver(userSwitchReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            userReceiverRegistered = false;
        }
        worker.shutdownNow();
    }

    private void startScreenOffLogWatcher() {
        if (checkSelfPermission(android.Manifest.permission.READ_LOGS) != PackageManager.PERMISSION_GRANTED) {
            AppPrefs.appendLog(this, "READ_LOGS pendente (tela apagada)");
            return;
        }
        if (logWatcherRunning) return;
        logWatcherRunning = true;
        logcatThread = new Thread(() -> {
            while (logWatcherRunning) {
                try {
                    ProcessBuilder pb = new ProcessBuilder(
                        "logcat", "-T", "1", "-v", "brief", "-s", "NtEssentialKeyImpl:W"
                    );
                    logcatProc = pb.start();
                    BufferedReader br = new BufferedReader(new InputStreamReader(logcatProc.getInputStream()));
                    long startedAt = android.os.SystemClock.elapsedRealtime();
                    String line;
                    while (logWatcherRunning && (line = br.readLine()) != null) {
                        // Ignore initial buffered line from -T 1 right at startup
                        if (android.os.SystemClock.elapsedRealtime() - startedAt < 800) {
                            continue;
                        }
                        if (line.contains("not allowed when screen is off")) {
                            mainHandler.post(() -> {
                                AppPrefs.setLastKey(this, "screen-off (NtEssentialKeyImpl)");
                                handleEssentialPress("tela apagada");
                            });
                        }
                    }
                } catch (Exception e) {
                    if (logWatcherRunning) {
                        AppPrefs.appendLog(this, "LogWatch err: " + e.getMessage());
                    }
                } finally {
                    if (logcatProc != null) {
                        logcatProc.destroy();
                        logcatProc = null;
                    }
                }
                if (logWatcherRunning) {
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }, "EssentialLogWatcher");
        logcatThread.start();
        AppPrefs.appendLog(this, "Monitor tela apagada (READ_LOGS) ativo");
    }

    private void stopScreenOffLogWatcher() {
        logWatcherRunning = false;
        if (logcatProc != null) {
            logcatProc.destroy();
            logcatProc = null;
        }
        if (logcatThread != null) {
            logcatThread.interrupt();
            logcatThread = null;
        }
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event == null) return false;
        int kc = event.getKeyCode();
        int sc = event.getScanCode();
        if (isStandardSystemKey(kc)) {
            return false;
        }

        InputDevice dev = event.getDevice();
        String devName = dev != null ? dev.getName() : "unknown";
        boolean isEssential = (sc == AppPrefs.getTargetScanCode(this))
            || (sc == 250)
            || (kc == KeyEvent.KEYCODE_UNKNOWN && devName.contains("gpio"));

        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            String desc = "keyCode=" + kc + " scan=" + sc + " dev=" + devName;
            AppPrefs.setLastKey(this, desc);
            AppPrefs.appendLog(this, "Key DOWN: " + desc);
        }

        if (!isEssential) {
            return false;
        }

        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            handleEssentialPress("tela ligada");
        }
        return true;
    }

    private static boolean isStandardSystemKey(int kc) {
        return kc == KeyEvent.KEYCODE_VOLUME_UP
            || kc == KeyEvent.KEYCODE_VOLUME_DOWN
            || kc == KeyEvent.KEYCODE_VOLUME_MUTE
            || kc == KeyEvent.KEYCODE_POWER
            || kc == KeyEvent.KEYCODE_BACK
            || kc == KeyEvent.KEYCODE_HOME
            || kc == KeyEvent.KEYCODE_APP_SWITCH
            || kc == KeyEvent.KEYCODE_HEADSETHOOK
            || kc == KeyEvent.KEYCODE_MEDIA_PLAY
            || kc == KeyEvent.KEYCODE_MEDIA_PAUSE
            || kc == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            || kc == KeyEvent.KEYCODE_MEDIA_NEXT
            || kc == KeyEvent.KEYCODE_MEDIA_PREVIOUS
            || kc == KeyEvent.KEYCODE_CAMERA
            || kc == KeyEvent.KEYCODE_FOCUS;
    }

    private void handleEssentialPress(String source) {
        long now = android.os.SystemClock.elapsedRealtime();
        // Shared 500ms cooldown prevents double-firing when screen just locked (both onKeyEvent and NtEssentialKeyImpl fire)
        if (now - lastTriggerElapsedMs < 500) {
            return;
        }
        if (AppPrefs.isDoubleClick(this)) {
            if (now - lastPressTimeMs > 500) {
                lastPressTimeMs = now;
                return;
            }
            lastPressTimeMs = 0L;
        }
        lastTriggerElapsedMs = now;

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        PowerManager.WakeLock wl = pm != null
            ? pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EssentialMedia:Press")
            : null;
        if (wl != null) wl.acquire(4000L);

        boolean pausedMedia = MediaHelper.togglePlayPause(this);
        AppPrefs.appendLog(this, (pausedMedia ? "Play->Pause (" : "Pause->Play (") + source + ")");

        if (AppPrefs.isSyncAmbient(this)) {
            final int level = AppPrefs.getAmbientLevel(this);
            worker.execute(() -> {
                try {
                    String res = SonyV2Client.setAmbientMode(
                        getApplicationContext(),
                        pausedMedia,
                        level,
                        m -> AppPrefs.appendLog(getApplicationContext(), m)
                    );
                    AppPrefs.appendLog(getApplicationContext(), "ULT WEAR: " + res);
                } finally {
                    if (wl != null && wl.isHeld()) wl.release();
                }
            });
        } else if (wl != null && wl.isHeld()) {
            wl.release();
        }
    }
}
