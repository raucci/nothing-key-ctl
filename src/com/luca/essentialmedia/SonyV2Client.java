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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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

    public static String setAmbientMode(Context ctx, boolean ambientOn, int ambientLevel, Logger logger) {
        BluetoothDevice dev = findUltWear(ctx);
        if (dev == null) {
            return "ULT WEAR nao pareado ou BT desligado";
        }
        BluetoothSocket sock = null;
        try {
            sock = openSocket(dev, logger);
            InputStream in = sock.getInputStream();
            OutputStream out = sock.getOutputStream();

            int[] seqHolder = new int[]{0};

            // 1. V2 INIT handshake: {0x00, 0x00}
            sendAndWaitAck(in, out, seqHolder, new byte[]{0x00, 0x00}, 1500, logger);

            // 2. Query current NCASM state to ensure headset is ready (best effort)
            sendAndWaitAck(in, out, seqHolder, new byte[]{0x66, 0x17}, 1200, logger);

            // 3. Set NCASM V2:
            // [0x68, 0x17, 0x01, effect(1=ON), type(0=NC, 1=ASM), voice(0=NORMAL), level(1..20)]
            byte modeByte = ambientOn ? (byte) 0x01 : (byte) 0x00;
            byte levelByte = ambientOn ? (byte) Math.max(1, Math.min(20, ambientLevel)) : (byte) 0x01;
            byte[] cmd = new byte[]{0x68, 0x17, 0x01, 0x01, modeByte, 0x00, levelByte};
            sendAndWaitAck(in, out, seqHolder, cmd, 1500, logger);

            return ambientOn ? "OK: Ambient Sound ON (lv " + levelByte + ")" : "OK: Noise Cancelling ON";
        } catch (Exception e) {
            String err = e.getClass().getSimpleName() + ": " + e.getMessage();
            if (logger != null) logger.log("BT err: " + err);
            return "Erro BT: " + err;
        } finally {
            if (sock != null) {
                try {
                    sock.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static BluetoothSocket openSocket(BluetoothDevice dev, Logger logger) throws IOException {
        BluetoothManager bm = null;
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter != null) {
            try {
                adapter.cancelDiscovery();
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
                    if (logger != null) logger.log("RFCOMM conectado (" + u.toString().substring(0, 8) + ", sec=" + secure + ")");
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
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                continue;
            }
            int b = in.read();
            if (b < 0) break;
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
                        if (logger != null && f.payload.length > 0) {
                            logger.log("MDR <- 0x" + String.format("%02X", f.payload[0] & 0xFF));
                        }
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
