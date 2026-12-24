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

/**
 * Minimal Qualcomm GAIA v3 client over Bluetooth Classic RFCOMM for Sennheiser MOMENTUM 4.
 * Tested against firmware 3.38.3 command layout (vendor 0x0495, feature 13 noise control).
 */
public final class Momentum4GaiaClient {

    public static final UUID CONTROL_UUID = UUID.fromString("a2129ff3-081b-4c45-8afe-469d9c4842ec");

    private static final int SYNC = 0xFF;
    private static final int VERSION = 0x03;
    private static final int VENDOR_SENNHEISER = 0x0495;
    private static final int HEADER_SIZE = 8;

    private static final int TYPE_NOTIFICATION = 1;
    private static final int TYPE_RESPONSE = 2;
    private static final int TYPE_ERROR = 3;

    private static final int CMD_ANC_MODE_SET = 0x1A00;
    private static final int CMD_ANC_MODE_EVENT = 0x1A81;
    private static final int CMD_TRANSPARENCY_SET = 0x1A02;
    private static final int CMD_MASTER_SET = 0x1A04;
    private static final int CMD_MASTER_EVENT = 0x1A85;

    private static final int MODE_ADAPTIVE = 0x03;

    private static final Object LOCK = new Object();
    private static BluetoothSocket cachedSocket;
    private static InputStream cachedIn;
    private static OutputStream cachedOut;
    private static boolean cachedMasterOn = false;
    private static boolean cachedAdaptiveOff = false;

    public interface Logger {
        void log(String msg);
    }

    private static final class Frame {
        final int vendor;
        final int command;
        final byte[] payload;

        Frame(int vendor, int command, byte[] payload) {
            this.vendor = vendor;
            this.command = command;
            this.payload = payload;
        }

        int type() {
            return (command >> 7) & 0x03;
        }

        int base() {
            return command & 0xFE7F;
        }
    }

    public static BluetoothDevice findMomentum4(Context ctx) {
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        if (bm == null) return null;
        BluetoothAdapter adapter = bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) return null;
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null) return null;
            for (BluetoothDevice d : bonded) {
                String name = d.getName();
                if (name != null && name.toUpperCase().contains("MOMENTUM 4")) {
                    return d;
                }
            }
            for (BluetoothDevice d : bonded) {
                ParcelUuid[] uuids = d.getUuids();
                if (uuids != null) {
                    for (ParcelUuid u : uuids) {
                        if (CONTROL_UUID.equals(u.getUuid())) {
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
            }
            cachedMasterOn = false;
            cachedAdaptiveOff = false;
        }
    }

    public static String warmUp(Context ctx, Logger logger) {
        synchronized (LOCK) {
            BluetoothDevice dev = findMomentum4(ctx);
            if (dev == null) {
                closeCached();
                return "MOMENTUM 4 nao encontrado";
            }
            try {
                ensureConnected(dev, logger);
                return "M4 GAIA cache pronto";
            } catch (Exception e) {
                closeCached();
                return "M4 warm err: " + e.getMessage();
            }
        }
    }

    public static String setAmbientMode(Context ctx, boolean transparencyOn, Logger logger) {
        synchronized (LOCK) {
            BluetoothDevice dev = findMomentum4(ctx);
            if (dev == null) {
                closeCached();
                return "MOMENTUM 4 nao pareado ou BT desligado";
            }
            int transparencyVal = transparencyOn ? 100 : 0;

            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    ensureConnected(dev, logger);
                    drainNotifications(cachedIn);

                    if (!cachedMasterOn) {
                        sendAndWaitAck(cachedIn, cachedOut, CMD_MASTER_SET, new byte[]{0x01}, 1200);
                        cachedMasterOn = true;
                    }
                    if (!cachedAdaptiveOff) {
                        sendAndWaitAck(cachedIn, cachedOut, CMD_ANC_MODE_SET, new byte[]{(byte) MODE_ADAPTIVE, 0x00}, 1200);
                        cachedAdaptiveOff = true;
                    }
                    sendAndWaitAck(cachedIn, cachedOut, CMD_TRANSPARENCY_SET, new byte[]{(byte) transparencyVal}, 1200);
                    return transparencyOn ? "OK: Transparency 100%" : "OK: ANC 100%";
                } catch (Exception e) {
                    if (logger != null) logger.log("M4 retry(" + attempt + "): " + e.getMessage());
                    closeCached();
                }
            }
            return "Erro M4: falha apos reconexao";
        }
    }

    private static void ensureConnected(BluetoothDevice dev, Logger logger) throws IOException {
        if (cachedSocket != null && cachedSocket.isConnected()) {
            return;
        }
        closeCached();
        IOException last = null;
        for (boolean secure : new boolean[]{false, true}) {
            BluetoothSocket s = null;
            try {
                s = secure
                    ? dev.createRfcommSocketToServiceRecord(CONTROL_UUID)
                    : dev.createInsecureRfcommSocketToServiceRecord(CONTROL_UUID);
                s.connect();
                cachedSocket = s;
                cachedIn = s.getInputStream();
                cachedOut = s.getOutputStream();
                cachedMasterOn = false;
                cachedAdaptiveOff = false;
                if (logger != null) logger.log("M4 GAIA RFCOMM ON (sec=" + secure + ")");
                return;
            } catch (IOException | SecurityException ex) {
                last = (ex instanceof IOException) ? (IOException) ex : new IOException(ex);
                if (s != null) {
                    try { s.close(); } catch (IOException ignored) {}
                }
            }
        }
        throw last != null ? last : new IOException("Falha ao abrir GAIA RFCOMM");
    }

    private static void drainNotifications(InputStream in) throws IOException {
        int avail = in.available();
        if (avail <= 0) return;
        byte[] tmp = new byte[Math.min(avail, 1024)];
        int n = in.read(tmp);
        if (n <= 0) return;
        int i = 0;
        while (i + HEADER_SIZE <= n) {
            if ((tmp[i] & 0xFF) != SYNC || (tmp[i + 1] & 0xFF) != VERSION) {
                i++;
                continue;
            }
            int flags = tmp[i + 2] & 0xFF;
            int len = tmp[i + 3] & 0xFF;
            int total = HEADER_SIZE + len + ((flags & 0x01) != 0 ? 1 : 0);
            if (i + total > n) break;
            int vendor = ((tmp[i + 4] & 0xFF) << 8) | (tmp[i + 5] & 0xFF);
            int cmd = ((tmp[i + 6] & 0xFF) << 8) | (tmp[i + 7] & 0xFF);
            byte[] payload = Arrays.copyOfRange(tmp, i + HEADER_SIZE, i + HEADER_SIZE + len);
            handleNotification(new Frame(vendor, cmd, payload));
            i += total;
        }
    }

    private static void handleNotification(Frame f) {
        if (f.vendor != VENDOR_SENNHEISER || f.type() != TYPE_NOTIFICATION) return;
        if (f.command == CMD_MASTER_EVENT && f.payload.length >= 1) {
            cachedMasterOn = (f.payload[0] & 0xFF) != 0;
        } else if (f.command == CMD_ANC_MODE_EVENT && f.payload.length >= 2) {
            for (int i = 0; i + 1 < f.payload.length; i += 2) {
                int modeId = f.payload[i] & 0xFF;
                int state = f.payload[i + 1] & 0xFF;
                if (modeId == MODE_ADAPTIVE) {
                    cachedAdaptiveOff = (state == 0);
                }
            }
        }
    }

    private static byte[] encodeFrame(int baseCmd, byte[] payload) {
        byte[] out = new byte[HEADER_SIZE + payload.length];
        out[0] = (byte) SYNC;
        out[1] = (byte) VERSION;
        out[2] = 0x00;
        out[3] = (byte) payload.length;
        out[4] = (byte) ((VENDOR_SENNHEISER >> 8) & 0xFF);
        out[5] = (byte) (VENDOR_SENNHEISER & 0xFF);
        out[6] = (byte) ((baseCmd >> 8) & 0xFF);
        out[7] = (byte) (baseCmd & 0xFF);
        System.arraycopy(payload, 0, out, HEADER_SIZE, payload.length);
        return out;
    }

    private static void sendAndWaitAck(InputStream in, OutputStream out, int baseCmd, byte[] payload, int timeoutMs) throws IOException {
        out.write(encodeFrame(baseCmd, payload));
        out.flush();

        long deadline = System.currentTimeMillis() + timeoutMs;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        while (System.currentTimeMillis() < deadline) {
            int avail = in.available();
            if (avail > 0) {
                byte[] chunk = new byte[Math.min(avail, 512)];
                int n = in.read(chunk);
                if (n < 0) throw new IOException("EOF");
                buf.write(chunk, 0, n);

                byte[] data = buf.toByteArray();
                int idx = 0;
                while (idx + HEADER_SIZE <= data.length) {
                    if ((data[idx] & 0xFF) != SYNC || (data[idx + 1] & 0xFF) != VERSION) {
                        idx++;
                        continue;
                    }
                    int flags = data[idx + 2] & 0xFF;
                    int len = data[idx + 3] & 0xFF;
                    int total = HEADER_SIZE + len + ((flags & 0x01) != 0 ? 1 : 0);
                    if (idx + total > data.length) {
                        break;
                    }
                    int vendor = ((data[idx + 4] & 0xFF) << 8) | (data[idx + 5] & 0xFF);
                    int cmd = ((data[idx + 6] & 0xFF) << 8) | (data[idx + 7] & 0xFF);
                    byte[] fPayload = Arrays.copyOfRange(data, idx + HEADER_SIZE, idx + HEADER_SIZE + len);
                    Frame f = new Frame(vendor, cmd, fPayload);
                    idx += total;

                    if (f.type() == TYPE_NOTIFICATION) {
                        handleNotification(f);
                        continue;
                    }
                    if (f.vendor == VENDOR_SENNHEISER && f.base() == baseCmd) {
                        if (f.type() == TYPE_RESPONSE) {
                            return;
                        }
                        if (f.type() == TYPE_ERROR) {
                            int code = f.payload.length > 0 ? (f.payload[0] & 0xFF) : -1;
                            throw new IOException(String.format("GAIA rejeitou %04X (err=%d)", baseCmd, code));
                        }
                    }
                }
                if (idx > 0) {
                    buf.reset();
                    if (idx < data.length) {
                        buf.write(data, idx, data.length - idx);
                    }
                }
            } else {
                try {
                    Thread.sleep(3);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrompido");
                }
            }
        }
        throw new IOException(String.format("GAIA timeout %04X", baseCmd));
    }
}
