package com.luca.essentialmedia;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.os.ParcelUuid;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;

public final class SonyV2Client {

    public static final UUID UUID_V2_ALT = UUID.fromString("956c7b26-d49a-4ba8-b03f-b17d393cb6e2");
    public static final UUID UUID_V2_MAIN = UUID.fromString("956c7b26-b496-4447-ad7b-3a47900d8c86");

    private static final int START_MARKER = 0x3E;
    private static final int END_MARKER = 0x3C;
    private static final int ESCAPE_MARKER = 0x3D;

    private static final byte DATA_TYPE_ACK = 1;
    private static final byte DATA_TYPE_MDR = 12;

    private static final Object LOCK = new Object();
    private static BluetoothSocket cachedSocket;
    private static InputStream cachedIn;
    private static OutputStream cachedOut;
    private static int cachedSeq = 0;

    public interface Logger {
        void log(String msg);
    }

    private static final class Frame {
        final byte type;
        final int seq;
        final byte[] payload;

        Frame(byte type, int seq, byte[] payload) {
            this.type = type;
            this.seq = seq;
            this.payload = payload;
        }
    }

    public static BluetoothDevice findUltWear(Context ctx) {
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        if (bm == null) return null;
        BluetoothAdapter adapter = bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) return null;
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null) return null;
            for (BluetoothDevice d : bonded) {
                String name = d.getName();
                if (name != null && name.toUpperCase().contains("ULT WEAR")) {
                    return d;
                }
            }
            for (BluetoothDevice d : bonded) {
                ParcelUuid[] uuids = d.getUuids();
                if (uuids != null) {
                    for (ParcelUuid u : uuids) {
                        UUID id = u.getUuid();
                        if (UUID_V2_ALT.equals(id) || UUID_V2_MAIN.equals(id)) {
                            return d;
                        }
                    }
                }
            }
        } catch (SecurityException ignored) {
        }
        return null;
    }

    public static boolean isConnectedCached() {
        synchronized (LOCK) {
            return cachedSocket != null && cachedSocket.isConnected();
        }
    }

    public static void closeCached() {
        synchronized (LOCK) {
            if (cachedSocket != null) {
                try {
                    cachedSocket.close();
                } catch (IOException ignored) {
                }
                cachedSocket = null;
                cachedIn = null;
                cachedOut = null;
                cachedSeq = 0;
            }
        }
    }

    public static String warmUp(Context ctx, Logger logger) {
        synchronized (LOCK) {
            BluetoothDevice dev = findUltWear(ctx);
            if (dev == null) {
                closeCached();
                return "ULT WEAR nao encontrado";
            }
            try {
                ensureConnected(ctx, dev, logger);
                return "BT cache pronto";
            } catch (Exception e) {
                closeCached();
                return "BT warm err: " + e.getMessage();
            }
        }
    }

    public static String setAmbientMode(Context ctx, boolean ambientOn, int ambientLevel, Logger logger) {
        synchronized (LOCK) {
            BluetoothDevice dev = findUltWear(ctx);
            if (dev == null) {
                closeCached();
                return "ULT WEAR nao pareado ou BT desligado";
            }
            byte modeByte = ambientOn ? (byte) 0x01 : (byte) 0x00;
            byte levelByte = ambientOn ? (byte) Math.max(1, Math.min(20, ambientLevel)) : (byte) 0x01;
            byte[] cmd = new byte[]{0x68, 0x17, 0x01, 0x01, modeByte, 0x00, levelByte};

            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    ensureConnected(ctx, dev, logger);
                    drainInput(cachedIn, cachedOut);
                    int[] seqHolder = new int[]{cachedSeq};
                    sendAndWaitAck(cachedIn, cachedOut, seqHolder, cmd, 900, logger);
                    cachedSeq = seqHolder[0];
                    return ambientOn ? "OK: Ambient Sound ON (lv " + levelByte + ")" : "OK: Noise Cancelling ON";
                } catch (Exception e) {
                    if (logger != null) logger.log("BT retry(" + attempt + "): " + e.getMessage());
                    closeCached();
                }
            }
            return "Erro BT: falha apos reconexao";
        }
    }

    private static void ensureConnected(Context ctx, BluetoothDevice dev, Logger logger) throws IOException {
        if (cachedSocket != null && cachedSocket.isConnected()) {
            return;
        }
        closeCached();
        BluetoothSocket sock = openSocket(ctx, dev, logger);
        InputStream in = sock.getInputStream();
        OutputStream out = sock.getOutputStream();
        int[] seqHolder = new int[]{0};
        sendAndWaitAck(in, out, seqHolder, new byte[]{0x00, 0x00}, 1200, logger);
        cachedSocket = sock;
        cachedIn = in;
        cachedOut = out;
        cachedSeq = seqHolder[0];
    }

    private static void drainInput(InputStream in, OutputStream out) throws IOException {
        while (in.available() > 0) {
            int b = in.read();
            if (b != START_MARKER) continue;
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            long deadline = System.currentTimeMillis() + 200;
            while (System.currentTimeMillis() < deadline) {
                if (in.available() <= 0) {
                    try { Thread.sleep(5); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                    continue;
                }
                int x = in.read();
                if (x < 0 || x == END_MARKER) break;
                buf.write(x);
            }
            Frame f = decodeBody(buf.toByteArray());
            if (f != null && f.type == DATA_TYPE_MDR) {
                out.write(encodeFrame(DATA_TYPE_ACK, (1 - (f.seq & 1)), new byte[0]));
                out.flush();
            }
        }
    }

    private static BluetoothSocket openSocket(Context ctx, BluetoothDevice dev, Logger logger) throws IOException {
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        if (bm != null && bm.getAdapter() != null) {
            try {
                bm.getAdapter().cancelDiscovery();
            } catch (SecurityException ignored) {
            }
        }
        UUID[] uuids = new UUID[]{UUID_V2_ALT, UUID_V2_MAIN};
        IOException last = null;
        for (UUID u : uuids) {
            for (boolean secure : new boolean[]{true, false}) {
                BluetoothSocket s = null;
                try {
                    s = secure
                        ? dev.createRfcommSocketToServiceRecord(u)
                        : dev.createInsecureRfcommSocketToServiceRecord(u);
                    s.connect();
                    if (logger != null) logger.log("RFCOMM cache ON (" + u.toString().substring(0, 8) + ", sec=" + secure + ")");
                    return s;
                } catch (IOException | SecurityException ex) {
                    last = (ex instanceof IOException) ? (IOException) ex : new IOException(ex);
                    if (s != null) {
                        try { s.close(); } catch (IOException ignored) {}
                    }
                }
            }
        }
        throw last != null ? last : new IOException("Falha ao abrir RFCOMM");
    }

    private static void sendAndWaitAck(
        InputStream in,
        OutputStream out,
        int[] seqHolder,
        byte[] payload,
        int timeoutMs,
        Logger logger
    ) throws IOException {
        int seq = seqHolder[0] & 1;
        byte[] encoded = encodeFrame(DATA_TYPE_MDR, seq, payload);
        out.write(encoded);
        out.flush();

        long deadline = System.currentTimeMillis() + timeoutMs;
        ByteArrayOutputStream frameBuf = new ByteArrayOutputStream();
        boolean inFrame = false;

        while (System.currentTimeMillis() < deadline) {
            if (in.available() <= 0) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                continue;
            }
            int b = in.read();
            if (b < 0) throw new IOException("EOF");
            if (b == START_MARKER) {
                frameBuf.reset();
                inFrame = true;
                continue;
            }
            if (b == END_MARKER && inFrame) {
                inFrame = false;
                Frame f = decodeBody(frameBuf.toByteArray());
                if (f != null) {
                    if (f.type == DATA_TYPE_ACK) {
                        seqHolder[0] = f.seq & 1;
                        return;
                    }
                    if (f.type == DATA_TYPE_MDR) {
                        byte[] ack = encodeFrame(DATA_TYPE_ACK, (1 - (f.seq & 1)), new byte[0]);
                        out.write(ack);
                        out.flush();
                    }
                }
                continue;
            }
            if (inFrame) {
                frameBuf.write(b);
            }
        }
        seqHolder[0] = (seq + 1) & 1;
    }

    private static byte[] encodeFrame(byte type, int seq, byte[] payload) {
        int len = payload.length;
        byte[] raw = new byte[6 + len + 1];
        raw[0] = type;
        raw[1] = (byte) (seq & 1);
        raw[2] = (byte) ((len >> 24) & 0xFF);
        raw[3] = (byte) ((len >> 16) & 0xFF);
        raw[4] = (byte) ((len >> 8) & 0xFF);
        raw[5] = (byte) (len & 0xFF);
        System.arraycopy(payload, 0, raw, 6, len);

        int sum = 0;
        for (int i = 0; i < 6 + len; i++) {
            sum += (raw[i] & 0xFF);
        }
        raw[6 + len] = (byte) (sum & 0xFF);

        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length + 12);
        out.write(START_MARKER);
        for (byte b : raw) {
            int v = b & 0xFF;
            if (v == END_MARKER || v == ESCAPE_MARKER || v == START_MARKER) {
                out.write(ESCAPE_MARKER);
                out.write(v - 0x10);
            } else {
                out.write(v);
            }
        }
        out.write(END_MARKER);
        return out.toByteArray();
    }

    private static Frame decodeBody(byte[] escaped) {
        ByteArrayOutputStream rawOut = new ByteArrayOutputStream(escaped.length);
        for (int i = 0; i < escaped.length; i++) {
            int v = escaped[i] & 0xFF;
            if (v == ESCAPE_MARKER) {
                if (i + 1 >= escaped.length) return null;
                rawOut.write((escaped[++i] & 0xFF) + 0x10);
            } else {
                rawOut.write(v);
            }
        }
        byte[] u = rawOut.toByteArray();
        if (u.length < 7) return null;
        int len = ((u[2] & 0xFF) << 24) | ((u[3] & 0xFF) << 16) | ((u[4] & 0xFF) << 8) | (u[5] & 0xFF);
        if (len < 0 || u.length < 6 + len + 1) return null;
        int sum = 0;
        for (int i = 0; i < 6 + len; i++) sum += (u[i] & 0xFF);
        if ((byte) (sum & 0xFF) != u[6 + len]) return null;
        return new Frame(u[0], u[1] & 0xFF, Arrays.copyOfRange(u, 6, 6 + len));
    }
}
