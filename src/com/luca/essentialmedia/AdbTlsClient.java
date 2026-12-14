package com.luca.essentialmedia;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.provider.Settings;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * Self-contained loopback ADB over TLS 1.3 client used to start the uid=2000
 * pocket daemon automatically after reboots without requiring a PC.
 */
public final class AdbTlsClient {

    private static final int A_CNXN = 0x4e584e43;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;
    private static final int A_STLS = 0x534c5453;
    private static final int A_VERSION = 0x01000001;
    private static final int A_STLS_VERSION = 0x01000000;
    private static final int MAX_PAYLOAD = 1024 * 1024;

    public static final String POCKET_SCRIPT =
        "#!/system/bin/sh\n"
        + "PIDF=/data/local/tmp/essential_pocket.pid\n"
        + "if [ -f \"$PIDF\" ]; then\n"
        + "  OLD=$(cat \"$PIDF\" 2>/dev/null)\n"
        + "  if [ -n \"$OLD\" ] && kill -0 \"$OLD\" 2>/dev/null; then\n"
        + "    if tr '\\0' ' ' < \"/proc/$OLD/cmdline\" 2>/dev/null | grep -q \"essential_pocket.sh\"; then\n"
        + "      printf \"HELLO\\n\" | /system/bin/nc -w 1 127.0.0.1 18765 >/dev/null 2>&1\n"
        + "      exit 0\n"
        + "    fi\n"
        + "  fi\n"
        + "fi\n"
        + "echo $$ > \"$PIDF\"\n"
        + "printf \"HELLO\\n\" | /system/bin/nc -w 1 127.0.0.1 18765 >/dev/null 2>&1\n"
        + "(\n"
        + "  ME=$$\n"
        + "  while kill -0 \"$ME\" 2>/dev/null; do\n"
        + "    sleep 30\n"
        + "    kill -0 \"$ME\" 2>/dev/null || exit 0\n"
        + "    printf \"HELLO\\n\" | /system/bin/nc -w 1 127.0.0.1 18765 >/dev/null 2>&1\n"
        + "  done\n"
        + ") &\n"
        + "while true; do\n"
        + "  TS=$(date +\"%m-%d %H:%M:%S.000\")\n"
        + "  logcat -b system -T \"$TS\" -v brief -s NtEssentialKeyImpl:W | while IFS= read -r line; do\n"
        + "    case \"$line\" in\n"
        + "      *\"not allowed when screen is off\"*)\n"
        + "        printf \"PRESS\\n\" | /system/bin/nc -w 1 127.0.0.1 18765 >/dev/null 2>&1\n"
        + "        ;;\n"
        + "    esac\n"
        + "  done\n"
        + "  sleep 1\n"
        + "done\n";

    private static final class AdbPacket {
        final int cmd;
        final int arg0;
        final int arg1;
        final byte[] data;

        AdbPacket(int cmd, int arg0, int arg1, byte[] data) {
            this.cmd = cmd;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.data = data;
        }
    }

    public static boolean isWifiConnected(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        Network active = cm.getActiveNetwork();
        if (active == null) return false;
        NetworkCapabilities nc = cm.getNetworkCapabilities(active);
        return nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    public static boolean canSelfArm(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
            && AdbKeyUtil.hasKeyPair(ctx);
    }

    public static synchronized String armPocketDaemon(Context ctx) {
        if (!canSelfArm(ctx)) {
            return "auto-rearm pendente (permissao ou chave ausente)";
        }
        if (!isWifiConnected(ctx)) {
            return "sem Wi-Fi para TLS ADB";
        }
        int prevWifiAdb = 0;
        boolean toggled = false;
        try {
            prevWifiAdb = Settings.Global.getInt(ctx.getContentResolver(), "adb_wifi_enabled", 0);
            if (prevWifiAdb == 0) {
                Settings.Global.putInt(ctx.getContentResolver(), "adb_wifi_enabled", 1);
                toggled = true;
            }
            int port = discoverLocalTlsPort(ctx, 5000L);
            if (port <= 0) {
                return "porta TLS ADB nao respondeu";
            }
            AdbKeyUtil.Creds creds = AdbKeyUtil.load(ctx);
            String cmd = "cat <<'EM_EOF' > /data/local/tmp/essential_pocket.sh\n"
                + POCKET_SCRIPT
                + "EM_EOF\n"
                + "chmod 755 /data/local/tmp/essential_pocket.sh\n"
                + "setsid sh /data/local/tmp/essential_pocket.sh >/dev/null 2>&1 </dev/null &\n"
                + "sleep 0.2\n";
            runShellCommand(creds, port, cmd);
            return "OK: pocket daemon armado via 127.0.0.1:" + port;
        } catch (Exception e) {
            return "ERR: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            if (toggled) {
                try {
                    Settings.Global.putInt(ctx.getContentResolver(), "adb_wifi_enabled", 0);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static int discoverLocalTlsPort(Context ctx, long timeoutMs) {
        NsdManager nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) return -1;

        Set<String> localIps = getLocalIps();
        BlockingQueue<Integer> foundPort = new LinkedBlockingQueue<>();
        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String regType) {}
            @Override public void onDiscoveryStopped(String serviceType) {}
            @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) {}
            @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
            @Override public void onServiceLost(NsdServiceInfo serviceInfo) {}

            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                nsd.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                    @Override public void onResolveFailed(NsdServiceInfo si, int err) {}

                    @Override
                    public void onServiceResolved(NsdServiceInfo si) {
                        InetAddress host = si.getHost();
                        int p = si.getPort();
                        if (p <= 0) return;
                        if (host != null && (host.isLoopbackAddress() || localIps.contains(host.getHostAddress()))) {
                            foundPort.offer(p);
                        } else if (canConnectLoopback(p)) {
                            foundPort.offer(p);
                        }
                    }
                });
            }
        };

        try {
            nsd.discoverServices("_adb-tls-connect._tcp", NsdManager.PROTOCOL_DNS_SD, listener);
            Integer port = foundPort.poll(timeoutMs, TimeUnit.MILLISECONDS);
            return port != null ? port : -1;
        } catch (Exception e) {
            return -1;
        } finally {
            try {
                nsd.stopServiceDiscovery(listener);
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean canConnectLoopback(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 300);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static Set<String> getLocalIps() {
        Set<String> ips = new HashSet<>();
        try {
            Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
            if (nics == null) return ips;
            for (NetworkInterface nic : Collections.list(nics)) {
                for (InetAddress addr : Collections.list(nic.getInetAddresses())) {
                    String ha = addr.getHostAddress();
                    if (ha != null) {
                        int pct = ha.indexOf('%');
                        ips.add(pct > 0 ? ha.substring(0, pct) : ha);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return ips;
    }

    private static String runShellCommand(AdbKeyUtil.Creds creds, int port, String shellCmd) throws Exception {
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress("127.0.0.1", port), 2500);
        raw.setSoTimeout(5000);
        SSLSocket ssl = null;
        try {
            OutputStream rawOut = raw.getOutputStream();
            InputStream rawIn = raw.getInputStream();

            writePacket(rawOut, A_CNXN, A_VERSION, MAX_PAYLOAD,
                "host::features=shell_v2,cmd,stat_v2\0".getBytes(StandardCharsets.UTF_8));
            AdbPacket resp = readPacket(rawIn);
            if (resp.cmd != A_STLS) {
                throw new IOException("Esperado STLS, veio 0x" + Integer.toHexString(resp.cmd));
            }
            writePacket(rawOut, A_STLS, A_STLS_VERSION, 0, new byte[0]);

            SSLContext sc;
            try {
                sc = SSLContext.getInstance("TLSv1.3");
            } catch (Exception e) {
                sc = SSLContext.getInstance("TLS");
            }
            sc.init(
                new KeyManager[]{new SingleKeyManager(creds.privateKey, creds.certificate)},
                new TrustManager[]{new LoopbackTrustManager()},
                null
            );

            ssl = (SSLSocket) sc.getSocketFactory().createSocket(raw, "127.0.0.1", port, true);
            ssl.setUseClientMode(true);
            ssl.setSoTimeout(5000);
            ssl.startHandshake();

            OutputStream out = ssl.getOutputStream();
            InputStream in = ssl.getInputStream();

            AdbPacket cnxn = readPacket(in);
            if (cnxn.cmd != A_CNXN) {
                throw new IOException("TLS auth falhou ou chave nao pareada (cmd=0x"
                    + Integer.toHexString(cnxn.cmd) + ")");
            }

            int localId = 1;
            writePacket(out, A_OPEN, localId, 0, ("shell:" + shellCmd + "\0").getBytes(StandardCharsets.UTF_8));

            StringBuilder output = new StringBuilder();
            int remoteId = 0;
            while (true) {
                AdbPacket p = readPacket(in);
                if (p.cmd == A_OKAY) {
                    remoteId = p.arg0;
                } else if (p.cmd == A_WRTE) {
                    remoteId = p.arg0;
                    if (p.data.length > 0) {
                        output.append(new String(p.data, StandardCharsets.UTF_8));
                    }
                    writePacket(out, A_OKAY, localId, remoteId, new byte[0]);
                } else if (p.cmd == A_CLSE) {
                    writePacket(out, A_CLSE, localId, remoteId != 0 ? remoteId : p.arg0, new byte[0]);
                    break;
                }
            }
            return output.toString();
        } finally {
            if (ssl != null) {
                try { ssl.close(); } catch (Exception ignored) {}
            }
            try { raw.close(); } catch (Exception ignored) {}
        }
    }

    private static void writePacket(OutputStream out, int cmd, int arg0, int arg1, byte[] data) throws IOException {
        int sum = 0;
        for (byte b : data) sum += (b & 0xFF);
        ByteBuffer hdr = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(cmd);
        hdr.putInt(arg0);
        hdr.putInt(arg1);
        hdr.putInt(data.length);
        hdr.putInt(sum);
        hdr.putInt(cmd ^ 0xFFFFFFFF);
        out.write(hdr.array());
        if (data.length > 0) out.write(data);
        out.flush();
    }

    private static AdbPacket readPacket(InputStream in) throws IOException {
        DataInputStream dis = new DataInputStream(in);
        byte[] hdrBytes = new byte[24];
        dis.readFully(hdrBytes);
        ByteBuffer hdr = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN);
        int cmd = hdr.getInt();
        int arg0 = hdr.getInt();
        int arg1 = hdr.getInt();
        int len = hdr.getInt();
        hdr.getInt(); // crc32
        hdr.getInt(); // magic
        if (len < 0 || len > MAX_PAYLOAD) {
            throw new IOException("Tamanho de pacote invalido: " + len);
        }
        byte[] data = new byte[len];
        if (len > 0) dis.readFully(data);
        return new AdbPacket(cmd, arg0, arg1, data);
    }

    private static final class SingleKeyManager extends X509ExtendedKeyManager {
        private final PrivateKey key;
        private final X509Certificate[] chain;

        SingleKeyManager(PrivateKey key, X509Certificate cert) {
            this.key = key;
            this.chain = new X509Certificate[]{cert};
        }

        @Override public String[] getClientAliases(String keyType, Principal[] issuers) {
            return new String[]{"adb"};
        }
        @Override public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
            return "adb";
        }
        @Override public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, javax.net.ssl.SSLEngine engine) {
            return "adb";
        }
        @Override public String[] getServerAliases(String keyType, Principal[] issuers) { return null; }
        @Override public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) { return null; }
        @Override public X509Certificate[] getCertificateChain(String alias) {
            return "adb".equals(alias) ? chain : null;
        }
        @Override public PrivateKey getPrivateKey(String alias) {
            return "adb".equals(alias) ? key : null;
        }
    }

    private static final class LoopbackTrustManager implements X509TrustManager {
        @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
        @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }
}
