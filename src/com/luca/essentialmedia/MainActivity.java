package com.luca.essentialmedia;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private TextView statusTxt;
    private TextView lastKeyTxt;
    private TextView logTxt;

    private final BroadcastReceiver logReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshUi();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestPermissionsIfNeeded();
        handleProvisionIntent(getIntent());
        buildUi();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleProvisionIntent(intent);
        refreshUi();
    }

    private void handleProvisionIntent(Intent intent) {
        if (intent == null) return;
        String pk8B64 = intent.getStringExtra("import_adb_pk8");
        if (pk8B64 != null && !pk8B64.isEmpty()) {
            boolean force = intent.getBooleanExtra("force_import", false);
            if (!AdbKeyUtil.hasKeyPair(this) || force) {
                try {
                    AdbKeyUtil.importPkcs8Base64(this, pk8B64);
                    AppPrefs.appendLog(this, "Chave ADB local salva (" + AdbKeyUtil.getFingerprint(this) + ")");
                    EssentialKeyService.requestSelfArmAsync(this, "manual");
                } catch (Exception e) {
                    AppPrefs.appendLog(this, "Erro chave ADB: " + e.getMessage());
                }
            }
            intent.removeExtra("import_adb_pk8");
        }
        String tok = intent.getStringExtra("remote_token");
        if (tok != null && tok.trim().length() >= 16) {
            AppPrefs.setRemoteToken(this, tok);
            AppPrefs.appendLog(this, "Token LAN API atualizado");
            intent.removeExtra("remote_token");
        }
    }

    private void requestPermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT >= 31) {
            boolean needBt = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED;
            boolean needNotif = Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED;
            if (needBt && needNotif) {
                requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS}, 10);
            } else if (needBt) {
                requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 10);
            } else if (needNotif) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 10);
            }
        }
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0B0C10"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, dp(42), pad, dp(28));
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("ESSENTIAL // MEDIA");
        title.setTextColor(Color.WHITE);
        title.setTextSize(22f);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        root.addView(title);

        statusTxt = new TextView(this);
        statusTxt.setTextColor(Color.parseColor("#B5BAC7"));
        statusTxt.setTextSize(13f);
        statusTxt.setTypeface(Typeface.MONOSPACE);
        statusTxt.setPadding(0, dp(10), 0, dp(10));
        root.addView(statusTxt);

        lastKeyTxt = new TextView(this);
        lastKeyTxt.setTextColor(Color.parseColor("#38BDF8"));
        lastKeyTxt.setTextSize(12f);
        lastKeyTxt.setTypeface(Typeface.MONOSPACE);
        lastKeyTxt.setPadding(0, 0, 0, dp(14));
        root.addView(lastKeyTxt);

        addSwitch(root, "Exigir 2 cliques (anti-bolso)", AppPrefs.isDoubleClick(this), v -> AppPrefs.setDoubleClick(this, v));
        addSwitch(root, "Pause -> Ambient / Play -> ANC", AppPrefs.isSyncAmbient(this), v -> AppPrefs.setSyncAmbient(this, v));
        addSwitch(root, "Jogo sem midia: Mute+Amb / Desmute+ANC", AppPrefs.isGameMuteModeEnabled(this), v -> AppPrefs.setGameMuteModeEnabled(this, v));
        addSwitch(root, "Pocket Turbo (CPU pronta 0ms)", AppPrefs.isKeepCpuAwake(this), v -> {
            AppPrefs.setKeepCpuAwake(this, v);
            EssentialKeyService.updateKeepAwake(this);
        });
        addSwitch(root, "Cortar musica ao trocar perfil", AppPrefs.isProfileGuardEnabled(this), v -> AppPrefs.setProfileGuardEnabled(this, v));
        addSwitch(root, "Auto-rearm sem PC (Wi-Fi)", AppPrefs.isAutoRearmEnabled(this), v -> AppPrefs.setAutoRearmEnabled(this, v));
        addSwitch(root, "Controle LAN via PC (:18766)", AppPrefs.isLanApiEnabled(this), v -> {
            AppPrefs.setLanApiEnabled(this, v);
            EssentialKeyService.updateLanApiState(this);
        });

        LinearLayout row1 = makeRow();
        row1.addView(makeBtn("Acessibilidade", "#1F2430", () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        row1.addView(makeBtn("Notif Media", "#1F2430", () -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))));
        root.addView(row1);

        LinearLayout row2 = makeRow();
        row2.addView(makeBtn("Testar Ambient ON", "#0E7490", () -> testHeadset(true)));
        row2.addView(makeBtn("Testar ANC ON", "#4C1D95", () -> testHeadset(false)));
        root.addView(row2);

        LinearLayout row3 = makeRow();
        row3.addView(makeBtn("Re-armar (Wi-Fi)", "#065F46", () -> {
            AppPrefs.appendLog(this, "Solicitando auto-rearm...");
            EssentialKeyService.requestSelfArmAsync(this, "manual");
        }));
        row3.addView(makeBtn("Ativar Offline (4G)", "#7C2D12", () -> {
            EssentialKeyService.startForegroundLogWatcher(this);
            refreshUi();
        }));
        root.addView(row3);

        LinearLayout row4 = makeRow();
        row4.addView(makeBtn("Testar Play/Pause", "#1E293B", () -> {
            boolean paused = MediaHelper.togglePlayPause(this);
            AppPrefs.appendLog(this, "Teste manual: " + (paused ? "Play->Pause" : "Pause->Play"));
        }));
        row4.addView(makeBtn("Limpar Log", "#27272A", () -> AppPrefs.clearLogs(this)));
        root.addView(row4);

        TextView logHeader = new TextView(this);
        logHeader.setText("LOG DE EVENTOS");
        logHeader.setTextColor(Color.parseColor("#8892A6"));
        logHeader.setTextSize(11f);
        logHeader.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        logHeader.setPadding(0, dp(16), 0, dp(6));
        root.addView(logHeader);

        logTxt = new TextView(this);
        logTxt.setTextColor(Color.parseColor("#CBD5E1"));
        logTxt.setBackgroundColor(Color.parseColor("#11131A"));
        logTxt.setTextSize(11.5f);
        logTxt.setTypeface(Typeface.MONOSPACE);
        logTxt.setPadding(dp(12), dp(12), dp(12), dp(12));
        root.addView(logTxt);

        setContentView(scroll);
    }

    private void testHeadset(boolean ambientOn) {
        String active = EssentialKeyService.getActiveHeadsetName(this);
        AppPrefs.appendLog(this, "Testando BT (" + active + "): " + (ambientOn ? "Ambient/Transp ON" : "ANC ON"));
        Executors.newSingleThreadExecutor().execute(() -> {
            String res = EssentialKeyService.applyAmbientToActiveHeadset(
                getApplicationContext(),
                ambientOn,
                AppPrefs.getAmbientLevel(getApplicationContext()),
                m -> AppPrefs.appendLog(getApplicationContext(), m),
                m -> AppPrefs.appendLog(getApplicationContext(), m)
            );
            AppPrefs.appendLog(getApplicationContext(), "Resultado: " + res);
        });
    }

    private void addSwitch(LinearLayout parent, String label, boolean initial, java.util.function.Consumer<Boolean> onChange) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setChecked(initial);
        sw.setTextColor(Color.WHITE);
        sw.setTextSize(14f);
        sw.setPadding(dp(4), dp(10), dp(4), dp(10));
        sw.setOnCheckedChangeListener((b, checked) -> onChange.accept(checked));
        parent.addView(sw);
    }

    private LinearLayout makeRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.topMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    private Button makeBtn(String label, String hexBg, Runnable onClick) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(hexBg));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private boolean isNotifListenerEnabled() {
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (TextUtils.isEmpty(flat)) return false;
        ComponentName cn = new ComponentName(this, MediaNotifService.class);
        return flat.contains(cn.flattenToString());
    }

    private void refreshUi() {
        boolean acc = EssentialKeyService.isRunning();
        boolean nl = isNotifListenerEnabled();
        BluetoothDevice m4 = Momentum4GaiaClient.findMomentum4(this);
        BluetoothDevice ult = SonyV2Client.findUltWear(this);
        String activeHeadset = EssentialKeyService.getActiveHeadsetName(this);
        boolean anyCached = Momentum4GaiaClient.isConnectedCached() || SonyV2Client.isConnectedCached();
        boolean btPerm = Build.VERSION.SDK_INT < 31
            || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        boolean writeSec = checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
        boolean hasKey = AdbKeyUtil.hasKeyPair(this);
        boolean shellAlive = EssentialKeyService.isShellDaemonAlive();
        boolean offlineActive = EssentialKeyService.isOfflineLogWatcherActive();
        String pocketState = shellAlive
            ? "ATIVO (auto uid=2000)"
            : (offlineActive ? "ATIVO (offline 4G)" : "AGUARDANDO WI-FI / OFFLINE");
        String rearmState = (writeSec && hasKey)
            ? "PRONTO (" + AdbKeyUtil.getFingerprint(this) + ")"
            : (!writeSec ? "FALTA WRITE_SECURE_SETTINGS" : "FALTA CHAVE ADB");

        boolean blockKey = Settings.Secure.getInt(getContentResolver(), "nt_block_essential_key", 0) == 1;
        statusTxt.setText(
            "Acessibilidade: " + (acc ? "ATIVA" : "INATIVA") + "\n"
            + "Media Listener: " + (nl ? "ATIVO" : "INATIVO") + "\n"
            + "Bloqueio Jogo OS: " + (blockKey ? "BLOQUEADO (ajustar)" : "LIBERADO") + "\n"
            + "Pocket Tela Off: " + pocketState + "\n"
            + "Auto-Rearm sem PC: " + rearmState + "\n"
            + "BT Socket Cache: " + (anyCached ? "CONECTADO" : "EM ESPERA") + "\n"
            + "LAN API PC: " + (EssentialKeyService.isLanApiRunning() ? "ATIVA (:18766)" : "DESLIGADA") + "\n"
            + "Fone Ativo: " + activeHeadset + "\n"
            + "Permissao BT: " + (btPerm ? "OK" : "PENDENTE") + "\n"
            + "M4: " + (m4 != null ? m4.getName() + " (" + m4.getAddress() + ")" : "nao encontrado") + "\n"
            + "ULT WEAR: " + (ult != null ? ult.getName() + " (" + ult.getAddress() + ")" : "nao encontrado")
        );
        lastKeyTxt.setText("Ultima tecla: " + AppPrefs.getLastKey(this));
        logTxt.setText(AppPrefs.getLogs(this));
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter(AppPrefs.ACTION_LOG_UPDATED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(logReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(logReceiver, f);
        }
        refreshUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(logReceiver);
        } catch (IllegalArgumentException ignored) {
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
