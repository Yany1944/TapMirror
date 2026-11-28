package io.github.yany1944.tapmirror;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pairing (ECDH P-256, both screens show a 6-digit code to compare) and sealed messages
 * (AES-256-CBC, then HMAC-SHA256 over IV and ciphertext). Same as windows/src/Crypto.cs.
 */
final class Crypto {
    private Crypto() {}

    // X.509 header of an uncompressed P-256 public key, up to and including the 0x04 point marker
    private static final byte[] SPKI_HEAD = hex("3059301306072a8648ce3d020106082a8648ce3d03010703420004");

    static final class Keys {
        final byte[] enc, mac;

        Keys(byte[] secret) throws Exception {
            enc = hmac(secret, "enc".getBytes(StandardCharsets.US_ASCII));
            mac = hmac(secret, "mac".getBytes(StandardCharsets.US_ASCII));
        }
    }

    static KeyPair newPair() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    /** X and Y of the public key, 64 bytes. */
    static byte[] raw(PublicKey k) {
        byte[] enc = k.getEncoded();
        byte[] out = new byte[64];
        System.arraycopy(enc, enc.length - 64, out, 0, 64);
        return out;
    }

    /** SHA-256 of the ECDH result: what the PC's CNG derives too. */
    static byte[] secret(KeyPair mine, byte[] pcRaw) throws Exception {
        if (pcRaw == null || pcRaw.length != 64) throw new IllegalArgumentException("bad PC key");
        byte[] spki = new byte[SPKI_HEAD.length + 64];
        System.arraycopy(SPKI_HEAD, 0, spki, 0, SPKI_HEAD.length);
        System.arraycopy(pcRaw, 0, spki, SPKI_HEAD.length, 64);
        PublicKey pc = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(spki));
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(mine.getPrivate());
        ka.doPhase(pc, true);
        return MessageDigest.getInstance("SHA-256").digest(ka.generateSecret());
    }

    /** Binds the phone to its key before it sees the PC's; see docs/protocol.md. */
    static String commit(byte[] phoneRaw, byte[] nonce) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        sha.update("TapMirror commit".getBytes(StandardCharsets.US_ASCII));
        sha.update(phoneRaw);
        sha.update(nonce);
        return b64(sha.digest());
    }

    static String code(byte[] phoneRaw, byte[] pcRaw) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        sha.update("TapMirror pair".getBytes(StandardCharsets.US_ASCII));
        sha.update(phoneRaw);
        sha.update(pcRaw);
        byte[] h = sha.digest();
        long v = ((h[0] & 0xffL) << 24) | ((h[1] & 0xffL) << 16) | ((h[2] & 0xffL) << 8) | (h[3] & 0xffL);
        return String.format(java.util.Locale.ROOT, "%06d", v % 1000000);
    }

    static byte[] seal(Keys k, byte[] plain) throws Exception {
        byte[] iv = new byte[16];
        new SecureRandom().nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k.enc, "AES"), new IvParameterSpec(iv));
        byte[] ct = c.doFinal(plain);
        byte[] out = new byte[16 + ct.length + 32];
        System.arraycopy(iv, 0, out, 0, 16);
        System.arraycopy(ct, 0, out, 16, ct.length);
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(k.mac, "HmacSHA256"));
        m.update(out, 0, 16 + ct.length);
        System.arraycopy(m.doFinal(), 0, out, 16 + ct.length, 32);
        return out;
    }

    /** The plain bytes, or null if the data was changed or sealed with another key. */
    static byte[] open(Keys k, byte[] data) {
        try {
            if (data == null || data.length < 64 || (data.length - 48) % 16 != 0) return null;
            int ctLen = data.length - 48;
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(k.mac, "HmacSHA256"));
            m.update(data, 0, 16 + ctLen);
            byte[] want = m.doFinal();
            byte[] got = new byte[32];
            System.arraycopy(data, 16 + ctLen, got, 0, 32);
            if (!MessageDigest.isEqual(want, got)) return null;
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k.enc, "AES"), new IvParameterSpec(data, 0, 16));
            return c.doFinal(data, 16, ctLen);
        } catch (Exception e) {
            return null;
        }
    }

    static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static byte[] unb64(String s) {
        try {
            return Base64.getUrlDecoder().decode(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static byte[] hmac(byte[] key, byte[] data) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m.doFinal(data);
    }

    private static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}
