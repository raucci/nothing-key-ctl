package com.luca.essentialmedia;

import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class EssentialKeyService extends AccessibilityService {

    private static final String CHANNEL_ID = "essential_media_bg";
    private static final int NOTIF_ID = 101;
    private static volatile EssentialKeyService instance;

    private final ExecutorService btWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService armWorker = Executors.newSingleThreadExecutor();
    private final Object pressLock = new Object();
    private long lastPressTimeMs = 0L;
    private long lastTriggerElapsedMs = 0L;

    private boolean receiversRegistered = false;
    private volatile boolean logWatcherRunning = false;
    private Process logcatProc;
    private Thread logcatThread;
    private volatile boolean bridgeRunning = false;
    private ServerSocket bridgeServer;
    private Thread bridgeThread;
    private volatile boolean lanApiRunning = false;
    private ServerSocket lanApiServer;
    private Thread lanApiThread;
    private PowerManager.WakeLock keepAwakeLock;
    private ConnectivityManager.NetworkCallback wifiCallback;
    private volatile long lastShellHelloElapsedMs = 0L;
    private volatile long lastArmAttemptElapsedMs = 0L;
    private volatile String currentPkg = "";
    private volatile BluetoothA2dp btA2dp;
    private volatile BluetoothHeadset btHeadset;
    private final java.util.Map<String, Boolean> aclConnected = new java.util.HashMap<>();

    private final BluetoothProfile.ServiceListener profileListener = new BluetoothProfile.ServiceListener() {
        @Override
        public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (profile == BluetoothProfile.A2DP) {
                btA2dp = (BluetoothA2dp) proxy;
            } else if (profile == BluetoothProfile.HEADSET) {
                btHeadset = (BluetoothHeadset) proxy;
            }
            btWorker.execute(() -> warmUpConnectedHeadset());
        }

        @Override
        public void onServiceDisconnected(int profile) {
            if (profile == BluetoothProfile.A2DP) {
                btA2dp = null;
            } else if (profile == BluetoothProfile.HEADSET) {
                btHeadset = null;
            }
        }
    };

    private final BroadcastReceiver systemReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (Intent.ACTION_USER_BACKGROUND.equals(act)) {
                AppPrefs.appendLog(context, "UserEvt: USER_BACKGROUND");
                if (AppPrefs.isProfileGuardEnabled(context)) {
                    MediaHelper.pauseAll(context);
                    AppPrefs.appendLog(context, "Perfil em background -> midia pausada");
                }
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(act)) {
                BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d != null) {
                    synchronized (aclConnected) { aclConnected.put(d.getAddress(), Boolean.TRUE); }
                    String up = d.getName() != null ? d.getName().toUpperCase() : "";
                    if (up.contains("MOMENTUM 4")) {
                        btWorker.execute(() -> {
                            String w = Momentum4GaiaClient.warmUp(getApplicationContext(), m -> AppPrefs.appendLog(getApplicationContext(), m));
                            AppPrefs.appendLog(getApplicationContext(), w);
                        });
                    } else if (up.contains("ULT WEAR")) {
                        btWorker.execute(() -> {
                            String w = SonyV2Client.warmUp(getApplicationContext(), m -> AppPrefs.appendLog(getApplicationContext(), m));
                            AppPrefs.appendLog(getApplicationContext(), w);
                        });
                    }
                }
            } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(act)) {
                BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d != null) {
                    synchronized (aclConnected) { aclConnected.put(d.getAddress(), Boolean.FALSE); }
                    String up = d.getName() != null ? d.getName().toUpperCase() : "";
                    if (up.contains("MOMENTUM 4")) {
                        btWorker.execute(() -> {
                            Momentum4GaiaClient.closeCached();
                            AppPrefs.appendLog(getApplicationContext(), "MOMENTUM 4 desconectado -> cache BT fechado");
                        });
                    } else if (up.contains("ULT WEAR")) {
                        btWorker.execute(() -> {
                            SonyV2Client.closeCached();
                            AppPrefs.appendLog(getApplicationContext(), "ULT WEAR desconectado -> cache BT fechado");
                        });
                    }
                }
            }
        }
    };

    private boolean isAudioConnected(BluetoothDevice dev) {
        if (dev == null) return false;
        try {
            BluetoothA2dp a2dp = btA2dp;
            if (a2dp != null && a2dp.getConnectionState(dev) == BluetoothProfile.STATE_CONNECTED) {
                return true;
            }
            BluetoothHeadset hfp = btHeadset;
            if (hfp != null && hfp.getConnectionState(dev) == BluetoothProfile.STATE_CONNECTED) {
                return true;
            }
        } catch (SecurityException ignored) {
        }
        synchronized (aclConnected) {
            Boolean v = aclConnected.get(dev.getAddress());
            return Boolean.TRUE.equals(v);
        }
    }

    public static String getActiveHeadsetName(Context ctx) {
        EssentialKeyService svc = instance;
        BluetoothDevice m4 = Momentum4GaiaClient.findMomentum4(ctx);
        BluetoothDevice ult = SonyV2Client.findUltWear(ctx);
        if (svc != null) {
            if (svc.isAudioConnected(m4)) return "MOMENTUM 4";
            if (svc.isAudioConnected(ult)) return "ULT WEAR";
        }
        if (Momentum4GaiaClient.isConnectedCached()) return "MOMENTUM 4";
        if (SonyV2Client.isConnectedCached()) return "ULT WEAR";
        return "nenhum conectado";
    }

    public static String applyAmbientToActiveHeadset(Context ctx, boolean ambientOn, int ultLevel, Momentum4GaiaClient.Logger m4Log, SonyV2Client.Logger ultLog) {
        EssentialKeyService svc = instance;
        BluetoothDevice m4 = Momentum4GaiaClient.findMomentum4(ctx);
        BluetoothDevice ult = SonyV2Client.findUltWear(ctx);
        boolean m4Up = svc != null ? svc.isAudioConnected(m4) : Momentum4GaiaClient.isConnectedCached();
        boolean ultUp = svc != null ? svc.isAudioConnected(ult) : SonyV2Client.isConnectedCached();
        if (m4Up) {
            return "M4: " + Momentum4GaiaClient.setAmbientMode(ctx, ambientOn, m4Log);
        }
        if (ultUp) {
            return "ULT: " + SonyV2Client.setAmbientMode(ctx, ambientOn, ultLevel, ultLog);
        }
        if (m4 != null && ult == null) {
            return "M4: " + Momentum4GaiaClient.setAmbientMode(ctx, ambientOn, m4Log);
        }
        if (ult != null && m4 == null) {
            return "ULT: " + SonyV2Client.setAmbientMode(ctx, ambientOn, ultLevel, ultLog);
        }
        return "Nenhum fone BT conectado";
    }

    private void warmUpConnectedHeadset() {
        BluetoothDevice m4 = Momentum4GaiaClient.findMomentum4(this);
        if (isAudioConnected(m4)) {
            String w = Momentum4GaiaClient.warmUp(getApplicationContext(), m -> AppPrefs.appendLog(getApplicationContext(), m));
            AppPrefs.appendLog(getApplicationContext(), w);
            return;
        }
        BluetoothDevice ult = SonyV2Client.findUltWear(this);
        if (isAudioConnected(ult)) {
            String w = SonyV2Client.warmUp(getApplicationContext(), m -> AppPrefs.appendLog(getApplicationContext(), m));
            AppPrefs.appendLog(getApplicationContext(), w);
        }
    }

    private void bindBluetoothProfiles() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        if (bm == null) return;
        BluetoothAdapter adapter = bm.getAdapter();
        if (adapter == null) return;
        try {
            if (btA2dp == null) adapter.getProfileProxy(this, profileListener, BluetoothProfile.A2DP);
            if (btHeadset == null) adapter.getProfileProxy(this, profileListener, BluetoothProfile.HEADSET);
        } catch (SecurityException ignored) {
        }
    }

    private void unbindBluetoothProfiles() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
        if (adapter != null) {
            if (btA2dp != null) {
                try { adapter.closeProfileProxy(BluetoothProfile.A2DP, btA2dp); } catch (Exception ignored) {}
                btA2dp = null;
            }
            if (btHeadset != null) {
                try { adapter.closeProfileProxy(BluetoothProfile.HEADSET, btHeadset); } catch (Exception ignored) {}
                btHeadset = null;
            }
        }
    }

    public static boolean isRunning() {
        return instance != null;
    }

    public static boolean isBridgeRunning() {
        EssentialKeyService svc = instance;
        return svc != null && svc.bridgeRunning && svc.bridgeServer != null && !svc.bridgeServer.isClosed();
    }

    public static boolean isLanApiRunning() {
        EssentialKeyService svc = instance;
        return svc != null && svc.lanApiRunning && svc.lanApiServer != null && !svc.lanApiServer.isClosed();
    }

    public static void updateLanApiState(Context ctx) {
        EssentialKeyService svc = instance;
        if (svc != null) {
            if (AppPrefs.isLanApiEnabled(ctx)) {
                svc.startLanApi();
            } else {
                svc.stopLanApi();
            }
        }
    }

    public static boolean isShellDaemonAlive() {
        EssentialKeyService svc = instance;
        if (svc == null || svc.lastShellHelloElapsedMs == 0L) return false;
        return (SystemClock.elapsedRealtime() - svc.lastShellHelloElapsedMs) < 90_000L;
    }

    public static boolean isOfflineLogWatcherActive() {
        EssentialKeyService svc = instance;
        return svc != null && svc.logWatcherRunning;
    }

    public static void requestSelfArmAsync(Context ctx, String reason) {
        EssentialKeyService svc = instance;
        if (svc != null) {
            svc.scheduleSelfArm(reason, "manual".equals(reason));
        }
    }

    public static void startForegroundLogWatcher(Context ctx) {
        EssentialKeyService svc = instance;
        if (svc != null) {
            svc.startScreenOffLogWatcher();
        } else {
            AppPrefs.appendLog(ctx, "Ative a Acessibilidade primeiro");
        }
    }

    public static void updateKeepAwake(Context ctx) {
        EssentialKeyService svc = instance;
        if (svc != null) {
            svc.syncWakeLock();
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        startKeepAliveForeground();
        registerReceivers();
        bindBluetoothProfiles();
        syncWakeLock();
        startPocketBridge();
        if (AppPrefs.isLanApiEnabled(this)) {
            startLanApi();
        }
        btWorker.execute(() -> warmUpConnectedHeadset());
        scheduleSelfArm("startup", false);
        AppPrefs.appendLog(this, "AccessibilityService conectado (v1.7 M4+ULT+LAN)");
    }

    private void scheduleSelfArm(String reason, boolean forceNow) {
        if (!AppPrefs.isAutoRearmEnabled(this) && !forceNow) return;
        armWorker.execute(() -> {
            if (!forceNow) {
                try { Thread.sleep(1500); } catch (InterruptedException ignored) { return; }
                if (isShellDaemonAlive()) return;
                long now = SystemClock.elapsedRealtime();
                if (now - lastArmAttemptElapsedMs < 10_000L) return;
            }
            if (!AdbTlsClient.canSelfArm(getApplicationContext()) || !AdbTlsClient.isWifiConnected(getApplicationContext())) {
                return;
            }
            lastArmAttemptElapsedMs = SystemClock.elapsedRealtime();
            AppPrefs.appendLog(getApplicationContext(), "Auto-rearm (" + reason + ")...");
            String res = AdbTlsClient.armPocketDaemon(getApplicationContext());
            AppPrefs.appendLog(getApplicationContext(), res);
        });
    }

    private synchronized void syncWakeLock() {
        boolean want = AppPrefs.isKeepCpuAwake(this);
        if (want) {
            if (keepAwakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) {
                    keepAwakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EssentialMedia:AlwaysReady");
                    keepAwakeLock.setReferenceCounted(false);
                }
            }
            if (keepAwakeLock != null && !keepAwakeLock.isHeld()) {
                keepAwakeLock.acquire();
                AppPrefs.appendLog(this, "Pocket Turbo WakeLock ATIVO");
            }
        } else {
            if (keepAwakeLock != null && keepAwakeLock.isHeld()) {
                keepAwakeLock.release();
                AppPrefs.appendLog(this, "Pocket Turbo WakeLock DESATIVADO");
            }
        }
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
            .setContentText("Botao AI -> Play/Pause + M4 / ULT")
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

    private void registerReceivers() {
        if (receiversRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_USER_BACKGROUND);
        filter.addAction(Intent.ACTION_USER_FOREGROUND);
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(systemReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(systemReceiver, filter);
        }
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (cm != null && wifiCallback == null) {
            wifiCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    scheduleSelfArm("wifi", false);
                }
            };
            try {
                NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build();
                cm.registerNetworkCallback(req, wifiCallback);
            } catch (Exception ignored) {
            }
        }
        receiversRegistered = true;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkg = event.getPackageName();
        if (pkg == null) return;
        String p = pkg.toString();
        if (p.isEmpty() || "com.android.systemui".equals(p) || getPackageName().equals(p)) return;
        currentPkg = p;
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        instance = null;
        stopPocketBridge();
        stopLanApi();
        stopScreenOffLogWatcher();
        if (keepAwakeLock != null && keepAwakeLock.isHeld()) {
            keepAwakeLock.release();
        }
        Momentum4GaiaClient.closeCached();
        SonyV2Client.closeCached();
        unbindBluetoothProfiles();
        if (receiversRegistered) {
            try {
                unregisterReceiver(systemReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm != null && wifiCallback != null) {
                try { cm.unregisterNetworkCallback(wifiCallback); } catch (Exception ignored) {}
                wifiCallback = null;
            }
            receiversRegistered = false;
        }
        btWorker.shutdownNow();
        armWorker.shutdownNow();
    }

    private void startPocketBridge() {
        if (bridgeRunning) return;
        bridgeRunning = true;
        bridgeThread = new Thread(() -> {
            try {
                bridgeServer = new ServerSocket(18765, 8, InetAddress.getByName("127.0.0.1"));
                AppPrefs.appendLog(this, "Pocket Bridge 127.0.0.1:18765 ATIVO");
                while (bridgeRunning && !bridgeServer.isClosed()) {
                    Socket s = bridgeServer.accept();
                    try {
                        s.setSoTimeout(500);
                        BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream()));
                        String cmd = r.readLine();
                        OutputStream os = s.getOutputStream();
                        if ("PING".equalsIgnoreCase(cmd)) {
                            os.write("PONG\n".getBytes(StandardCharsets.UTF_8));
                            os.flush();
                        } else if ("HELLO".equalsIgnoreCase(cmd)) {
                            boolean wasDead = !isShellDaemonAlive();
                            lastShellHelloElapsedMs = SystemClock.elapsedRealtime();
                            os.write("OK\n".getBytes(StandardCharsets.UTF_8));
                            os.flush();
                            stopScreenOffLogWatcher();
                            if (wasDead) {
                                AppPrefs.appendLog(this, "Pocket Shell uid=2000 ATIVO");
                            }
                        } else if (cmd != null && cmd.startsWith("PRESS")) {
                            lastShellHelloElapsedMs = SystemClock.elapsedRealtime();
                            os.write("OK\n".getBytes(StandardCharsets.UTF_8));
                            os.flush();
                            AppPrefs.setLastKey(this, "pocket-bridge (tela apagada)");
                            handleEssentialPress("pocket bridge");
                        }
                    } catch (Exception ignored) {
                    } finally {
                        try { s.close(); } catch (Exception ignored) {}
                    }
                }
            } catch (Exception e) {
                if (bridgeRunning) {
                    AppPrefs.appendLog(this, "Bridge err: " + e.getMessage());
                }
            }
        }, "PocketBridge");
        bridgeThread.start();
    }

    private void stopPocketBridge() {
        bridgeRunning = false;
        if (bridgeServer != null) {
            try { bridgeServer.close(); } catch (Exception ignored) {}
            bridgeServer = null;
        }
        if (bridgeThread != null) {
            bridgeThread.interrupt();
            bridgeThread = null;
        }
    }

    private static boolean isPrivateLanAddress(InetAddress addr) {
        if (addr == null) return false;
        if (addr.isLoopbackAddress() || addr.isSiteLocalAddress()) return true;
        byte[] b = addr.getAddress();
        if (b == null || b.length != 4) return false;
        int b0 = b[0] & 0xFF;
        int b1 = b[1] & 0xFF;
        return b0 == 127 || b0 == 10 || (b0 == 192 && b1 == 168) || (b0 == 172 && b1 >= 16 && b1 <= 31);
    }

    private static String extractQueryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        String[] pairs = query.split("&");
        for (String p : pairs) {
            int eq = p.indexOf('=');
            if (eq > 0 && key.equals(p.substring(0, eq))) {
                return p.substring(eq + 1);
            }
        }
        return "";
    }

    private static String jsonEscape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private void sendHttpJson(OutputStream os, int status, String statusText, String body) throws Exception {
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + status + " " + statusText + "\r\n"
            + "Content-Type: application/json; charset=utf-8\r\n"
            + "Connection: close\r\n"
            + "Content-Length: " + data.length + "\r\n\r\n";
        os.write(hdr.getBytes(StandardCharsets.US_ASCII));
        os.write(data);
        os.flush();
    }

    private void startLanApi() {
        if (lanApiRunning) return;
        lanApiRunning = true;
        lanApiThread = new Thread(() -> {
            try {
                lanApiServer = new ServerSocket(18766, 8);
                AppPrefs.appendLog(this, "LAN API :18766 ATIVA (token)");
                while (lanApiRunning && !lanApiServer.isClosed()) {
                    final Socket s = lanApiServer.accept();
                    btWorker.execute(() -> handleLanClient(s));
                }
            } catch (Exception e) {
                if (lanApiRunning) {
                    AppPrefs.appendLog(this, "LAN API err: " + e.getMessage());
                }
            }
        }, "M4LanApi");
        lanApiThread.start();
    }

    private void handleLanClient(Socket s) {
        try {
            s.setSoTimeout(1500);
            OutputStream os = s.getOutputStream();
            if (!isPrivateLanAddress(s.getInetAddress())) {
                sendHttpJson(os, 403, "Forbidden", "{\"ok\":false,\"error\":\"lan_only\"}");
                return;
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
            String reqLine = r.readLine();
            if (reqLine == null || !reqLine.startsWith("GET ")) {
                sendHttpJson(os, 400, "Bad Request", "{\"ok\":false,\"error\":\"bad_request\"}");
                return;
            }
            String[] parts = reqLine.split(" ");
            String target = parts.length > 1 ? parts[1] : "/";
            int qIdx = target.indexOf('?');
            String path = qIdx >= 0 ? target.substring(0, qIdx) : target;
            String query = qIdx >= 0 ? target.substring(qIdx + 1) : "";

            String expected = AppPrefs.getOrCreateRemoteToken(getApplicationContext());
            String got = extractQueryParam(query, "token");
            boolean okTok = java.security.MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                got.getBytes(StandardCharsets.UTF_8)
            );
            if (!okTok) {
                sendHttpJson(os, 401, "Unauthorized", "{\"ok\":false,\"error\":\"unauthorized\"}");
                return;
            }

            if ("/status".equals(path)) {
                String active = getActiveHeadsetName(getApplicationContext());
                sendHttpJson(os, 200, "OK", "{\"ok\":true,\"headset\":\"" + jsonEscape(active) + "\"}");
                return;
            }
            if (!"/m4".equals(path)) {
                sendHttpJson(os, 404, "Not Found", "{\"ok\":false,\"error\":\"not_found\"}");
                return;
            }

            String mode = extractQueryParam(query, "mode").toLowerCase(java.util.Locale.US);
            if (!"ambient".equals(mode) && !"anc".equals(mode)) {
                sendHttpJson(os, 400, "Bad Request", "{\"ok\":false,\"error\":\"bad_mode\"}");
                return;
            }
            boolean ambientOn = "ambient".equals(mode);
            long t0 = SystemClock.elapsedRealtime();
            String res = applyAmbientToActiveHeadset(
                getApplicationContext(),
                ambientOn,
                AppPrefs.getAmbientLevel(getApplicationContext()),
                m -> AppPrefs.appendLog(getApplicationContext(), m),
                m -> AppPrefs.appendLog(getApplicationContext(), m)
            );
            long dt = SystemClock.elapsedRealtime() - t0;
            AppPrefs.appendLog(getApplicationContext(), "LAN (" + dt + "ms) " + mode + ": " + res);
            boolean ok = res.contains("OK:");
            sendHttpJson(os, ok ? 200 : 502, ok ? "OK" : "Bad Gateway",
                "{\"ok\":" + ok + ",\"ms\":" + dt + ",\"result\":\"" + jsonEscape(res) + "\"}");
        } catch (Exception ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private void stopLanApi() {
        lanApiRunning = false;
        if (lanApiServer != null) {
            try { lanApiServer.close(); } catch (Exception ignored) {}
            lanApiServer = null;
        }
        if (lanApiThread != null) {
            lanApiThread.interrupt();
            lanApiThread = null;
        }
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
                        "logcat", "-b", "system", "-T", "1", "-v", "brief", "-s", "NtEssentialKeyImpl:W"
                    );
                    logcatProc = pb.start();
                    BufferedReader br = new BufferedReader(new InputStreamReader(logcatProc.getInputStream()));
                    long startedAt = SystemClock.elapsedRealtime();
                    String line;
                    while (logWatcherRunning && (line = br.readLine()) != null) {
                        if (line.startsWith("---------")) {
                            continue;
                        }
                        if (SystemClock.elapsedRealtime() - startedAt < 500) {
                            continue;
                        }
                        if (line.contains("not allowed when screen is off")) {
                            AppPrefs.setLastKey(this, "screen-off (NtEssentialKeyImpl)");
                            handleEssentialPress("tela apagada");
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
                        Thread.sleep(1000);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }, "EssentialLogWatcher");
        logcatThread.start();
        AppPrefs.appendLog(this, "Monitor tela apagada (system READ_LOGS) ativo");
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

    private boolean isNothingGameModeActive() {
        try {
            return Settings.Secure.getInt(getContentResolver(), "nt_game_mode_gaming", 0) == 1;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void handleEssentialPress(String source) {
        synchronized (pressLock) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastTriggerElapsedMs < 450) {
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
        }

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        PowerManager.WakeLock wl = pm != null
            ? pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EssentialMedia:Press")
            : null;
        if (wl != null) wl.acquire(3000L);

        boolean isScreenOff = "pocket bridge".equals(source) || "tela apagada".equals(source);
        boolean sessionPlaying = MediaHelper.isActiveMediaSessionPlaying(this);
        boolean streamMuted = MediaHelper.isStreamMuted(this);
        boolean storedGameMuted = AppPrefs.isGameMuted(this);
        if (storedGameMuted && !streamMuted) {
            AppPrefs.setGameMuted(this, false);
            storedGameMuted = false;
        }

        boolean gameMuteEnabled = AppPrefs.isGameMuteModeEnabled(this);
        boolean nonSessionAudio = MediaHelper.isNonSessionAudioActive(this);
        boolean inNothingGameMode = isNothingGameModeActive();
        String pausedPkg = AppPrefs.getPausedMediaPkg(this);
        boolean pausedInSameApp = AppPrefs.wasMediaPausedByButton(this)
            && !pausedPkg.isEmpty()
            && pausedPkg.equals(currentPkg);

        boolean useGameMute = gameMuteEnabled && !isScreenOff && !sessionPlaying && (
            storedGameMuted
            || (!pausedInSameApp && (nonSessionAudio || inNothingGameMode))
        );

        final boolean ambientOn;
        final String actionLog;
        if (useGameMute) {
            boolean willMute = !storedGameMuted;
            if (willMute) {
                MediaHelper.muteMusicStream(this);
                AppPrefs.setGameMuted(this, true);
                AppPrefs.setPausedMedia(this, false, "");
                ambientOn = true;
                actionLog = "Jogo: Mute + Ambient (" + source + ")";
            } else {
                MediaHelper.unmuteMusicStream(this);
                AppPrefs.setGameMuted(this, false);
                ambientOn = false;
                actionLog = "Jogo: Unmute + ANC (" + source + ")";
            }
        } else {
            boolean willPause = isScreenOff ? MediaHelper.isAnyMediaPlaying(this) : sessionPlaying;
            ambientOn = willPause;
            if (willPause) {
                AppPrefs.setPausedMedia(this, true, currentPkg);
            } else {
                AppPrefs.setPausedMedia(this, false, "");
            }
            MediaHelper.togglePlayPause(this, willPause);
            actionLog = (willPause ? "Play->Pause (" : "Pause->Play (") + source + ")";
        }

        if (AppPrefs.isSyncAmbient(this)) {
            final int level = AppPrefs.getAmbientLevel(this);
            btWorker.execute(() -> {
                try {
                    long t0 = SystemClock.elapsedRealtime();
                    String res = applyAmbientToActiveHeadset(
                        getApplicationContext(),
                        ambientOn,
                        level,
                        m -> AppPrefs.appendLog(getApplicationContext(), m),
                        m -> AppPrefs.appendLog(getApplicationContext(), m)
                    );
                    long dt = SystemClock.elapsedRealtime() - t0;
                    AppPrefs.appendLog(getApplicationContext(), "BT (" + dt + "ms): " + res);
                } finally {
                    if (wl != null && wl.isHeld()) wl.release();
                }
            });
        } else if (wl != null && wl.isHeld()) {
            wl.release();
        }

        AppPrefs.appendLog(this, actionLog);
    }
}
