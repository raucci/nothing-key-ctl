package com.luca.essentialmedia;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;

/**
 * Manages the device-local RSA-2048 keypair and self-signed X.509 certificate
 * used to authenticate against Android's loopback Wireless ADB (_adb-tls-connect._tcp).
 */
public final class AdbKeyUtil {

    private static final String PRIV_FILE = "adb_client.pk8";
    private static final String CERT_FILE = "adb_client.der";

    public static final class Creds {
        public final PrivateKey privateKey;
        public final X509Certificate certificate;
        public final RSAPublicKey publicKey;

        Creds(PrivateKey pk, X509Certificate cert, RSAPublicKey pub) {
            this.privateKey = pk;
            this.certificate = cert;
            this.publicKey = pub;
        }
    }

    public static boolean hasKeyPair(Context ctx) {
        File f1 = new File(ctx.getFilesDir(), PRIV_FILE);
        File f2 = new File(ctx.getFilesDir(), CERT_FILE);
        return f1.exists() && f2.exists() && f1.length() > 100 && f2.length() > 100;
    }

    public static synchronized Creds load(Context ctx) throws Exception {
        byte[] pk8 = readBytes(new File(ctx.getFilesDir(), PRIV_FILE));
        byte[] der = readBytes(new File(ctx.getFilesDir(), CERT_FILE));
        PrivateKey pk = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pk8));
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
            .generateCertificate(new ByteArrayInputStream(der));
        return new Creds(pk, cert, (RSAPublicKey) cert.getPublicKey());
    }

    public static synchronized Creds generateAndSave(Context ctx) throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        return saveKeyPair(ctx, kp.getPrivate(), (RSAPublicKey) kp.getPublic());
    }

    public static synchronized Creds importPkcs8Base64(Context ctx, String pemOrB64) throws Exception {
        String clean = pemOrB64
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replaceAll("\\s+", "");
        byte[] pk8 = Base64.decode(clean, Base64.DEFAULT);
        PrivateKey pk = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pk8));
        if (!(pk instanceof RSAPrivateCrtKey)) {
            throw new IllegalArgumentException("Chave privada precisa ser RSA CRT PKCS#8");
        }
        RSAPrivateCrtKey crt = (RSAPrivateCrtKey) pk;
        RSAPublicKey pub = (RSAPublicKey) KeyFactory.getInstance("RSA")
            .generatePublic(new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
        return saveKeyPair(ctx, pk, pub);
    }

    public static synchronized void clear(Context ctx) {
        new File(ctx.getFilesDir(), PRIV_FILE).delete();
        new File(ctx.getFilesDir(), CERT_FILE).delete();
    }

    public static String getFingerprint(Context ctx) {
        try {
            Creds c = load(ctx);
            byte[] sha = MessageDigest.getInstance("SHA-256").digest(c.certificate.getEncoded());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8 && i < sha.length; i++) {
                if (i > 0) sb.append(':');
                sb.append(String.format("%02X", sha[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return "sem-chave";
        }
    }

    public static String toAndroidPubKey(RSAPublicKey pub, String comment) {
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().mod(r32);
        BigInteger r = BigInteger.ONE.shiftLeft(2048);
        BigInteger rr = r.multiply(r).mod(n);

        ByteBuffer buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(64);
        buf.putInt(n0inv.intValue());
        buf.put(toLittleEndianUnsigned(n, 256));
        buf.put(toLittleEndianUnsigned(rr, 256));
        buf.putInt(pub.getPublicExponent().intValue());

        String b64 = Base64.encodeToString(buf.array(), Base64.NO_WRAP);
        return b64 + " " + comment;
    }

    private static Creds saveKeyPair(Context ctx, PrivateKey pk, RSAPublicKey pub) throws Exception {
        byte[] certDer = buildSelfSignedX509(pk, pub);
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
            .generateCertificate(new ByteArrayInputStream(certDer));
        writeBytes(new File(ctx.getFilesDir(), PRIV_FILE), pk.getEncoded());
        writeBytes(new File(ctx.getFilesDir(), CERT_FILE), certDer);
        return new Creds(pk, cert, pub);
    }

    private static byte[] buildSelfSignedX509(PrivateKey pk, RSAPublicKey pub) throws Exception {
        byte[] oidSha256Rsa = derTag(0x06, new byte[]{
            0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x0b
        });
        byte[] algId = derSeq(concat(oidSha256Rsa, new byte[]{0x05, 0x00}));

        byte[] oidCn = derTag(0x06, new byte[]{0x55, 0x04, 0x03});
        byte[] cnVal = derTag(0x13, "EssentialMedia".getBytes(StandardCharsets.US_ASCII));
        byte[] rdn = derTag(0x31, derSeq(concat(oidCn, cnVal)));
        byte[] name = derSeq(rdn);

        byte[] validity = derSeq(concat(
            derTag(0x17, "240101000000Z".getBytes(StandardCharsets.US_ASCII)),
            derTag(0x17, "491231235959Z".getBytes(StandardCharsets.US_ASCII))
        ));

        byte[] version = derTag(0xA0, derInt(BigInteger.valueOf(2)));
        byte[] serial = derInt(BigInteger.valueOf(System.currentTimeMillis() & 0x7FFFFFFFL | 1L));
        byte[] spki = pub.getEncoded();

        byte[] tbs = derSeq(concatAll(version, serial, algId, name, validity, name, spki));

        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(pk);
        sig.update(tbs);
        byte[] sigBytes = sig.sign();

        byte[] bitSig = new byte[1 + sigBytes.length];
        System.arraycopy(sigBytes, 0, bitSig, 1, sigBytes.length);
        return derSeq(concatAll(tbs, algId, derTag(0x03, bitSig)));
    }

    private static byte[] toLittleEndianUnsigned(BigInteger val, int size) {
        byte[] be = val.toByteArray();
        byte[] out = new byte[size];
        int srcPos = Math.max(0, be.length - size);
        int len = Math.min(size, be.length);
        for (int i = 0; i < len; i++) {
            out[i] = be[be.length - 1 - i];
        }
        return out;
    }

    private static byte[] derInt(BigInteger v) {
        return derTag(0x02, v.toByteArray());
    }

    private static byte[] derSeq(byte[] content) {
        return derTag(0x30, content);
    }

    private static byte[] derTag(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 0x80) {
            out.write(len);
        } else if (len <= 0xFF) {
            out.write(0x81);
            out.write(len);
        } else {
            out.write(0x82);
            out.write((len >> 8) & 0xFF);
            out.write(len & 0xFF);
        }
        out.write(content, 0, len);
        return out.toByteArray();
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static byte[] concatAll(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) total += p.length;
        byte[] out = new byte[total];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, off, p.length);
            off += p.length;
        }
        return out;
    }

    private static byte[] readBytes(File f) throws Exception {
        byte[] out = new byte[(int) f.length()];
        try (FileInputStream fis = new FileInputStream(f)) {
            int off = 0;
            while (off < out.length) {
                int r = fis.read(out, off, out.length - off);
                if (r < 0) break;
                off += r;
            }
        }
        return out;
    }

    private static void writeBytes(File f, byte[] data) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
    }
}
