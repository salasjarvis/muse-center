package com.musecenter.musedashboard;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Noise_XX_25519_AESGCM_SHA256 initiator, pure Java 8, no third-party libs.
 *
 * <p>Reference behaviour: the {@code snow} crate usage in the Apache-2.0
 * "diehao" protocol_muse.rs (empty prologue, empty handshake payloads,
 * stateless transport with explicit 64-bit nonces). This class re-implements
 * the Noise specification (revision 34) SymmetricState / HandshakeState for
 * the XX pattern only:
 *
 * <pre>
 *   -&gt; e
 *   &lt;- e, ee, s, es
 *   -&gt; s, se
 * </pre>
 *
 * <p>X25519 is a BigInteger Montgomery ladder (RFC 7748). BigInteger is not
 * constant-time; see the handover notes for that accepted risk. AES-GCM uses
 * the JCA provider, HKDF is the Noise variant of HKDF-SHA256 (empty info,
 * counter bytes 0x01/0x02/0x03 appended after the previous output).
 */
public final class NoiseXX {

    public static final String PROTOCOL_NAME = "Noise_XX_25519_AESGCM_SHA256";
    private static final int HASH_LEN = 32;
    private static final int TAG_LEN = 16;
    private static final SecureRandom RNG = new SecureRandom();

    private NoiseXX() {}

    // ---------------------------------------------------------------- X25519

    private static final BigInteger P =
            BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger A24 = BigInteger.valueOf(121665);

    /** Generates a fresh X25519 key pair: {@code [privateKey32, publicKey32]}. */
    public static byte[][] generateKeyPair() {
        byte[] priv = new byte[32];
        RNG.nextBytes(priv);
        return new byte[][]{priv, x25519Base(priv)};
    }

    /** X25519 with the base point u=9. */
    public static byte[] x25519Base(byte[] privateKey) {
        byte[] base = new byte[32];
        base[0] = 9;
        return x25519(privateKey, base);
    }

    /**
     * RFC 7748 X25519. The scalar is clamped internally; the peer u-coordinate
     * has its top bit masked. Throws on an all-zero result (small-order peer
     * public key), which Noise requires aborting on.
     */
    public static byte[] x25519(byte[] privateKey, byte[] peerPublic) {
        if (privateKey == null || privateKey.length != 32
                || peerPublic == null || peerPublic.length != 32) {
            throw new IllegalArgumentException("X25519 keys must be 32 bytes");
        }
        byte[] k = privateKey.clone();
        k[0] &= (byte) 248;
        k[31] &= (byte) 127;
        k[31] |= (byte) 64;
        BigInteger scalar = decodeLittleEndian(k);
        byte[] uBytes = peerPublic.clone();
        uBytes[31] &= (byte) 127;
        BigInteger x1 = decodeLittleEndian(uBytes).mod(P);

        BigInteger x2 = BigInteger.ONE;
        BigInteger z2 = BigInteger.ZERO;
        BigInteger x3 = x1;
        BigInteger z3 = BigInteger.ONE;
        int swap = 0;
        for (int t = 254; t >= 0; t--) {
            int bit = scalar.testBit(t) ? 1 : 0;
            swap ^= bit;
            if (swap == 1) {
                BigInteger tmp = x2; x2 = x3; x3 = tmp;
                tmp = z2; z2 = z3; z3 = tmp;
            }
            swap = bit;

            BigInteger a = x2.add(z2).mod(P);
            BigInteger aa = a.multiply(a).mod(P);
            BigInteger b = x2.subtract(z2).mod(P);
            BigInteger bb = b.multiply(b).mod(P);
            BigInteger e = aa.subtract(bb).mod(P);
            BigInteger c = x3.add(z3).mod(P);
            BigInteger d = x3.subtract(z3).mod(P);
            BigInteger da = d.multiply(a).mod(P);
            BigInteger cb = c.multiply(b).mod(P);
            BigInteger daPlusCb = da.add(cb).mod(P);
            BigInteger daMinusCb = da.subtract(cb).mod(P);
            x3 = daPlusCb.multiply(daPlusCb).mod(P);
            z3 = x1.multiply(daMinusCb.multiply(daMinusCb).mod(P)).mod(P);
            x2 = aa.multiply(bb).mod(P);
            z2 = e.multiply(aa.add(A24.multiply(e).mod(P)).mod(P)).mod(P);
        }
        if (swap == 1) {
            BigInteger tmp = x2; x2 = x3; x3 = tmp;
            tmp = z2; z2 = z3; z3 = tmp;
        }
        BigInteger result = x2.multiply(z2.modPow(P.subtract(BigInteger.valueOf(2)), P)).mod(P);
        byte[] out = encodeLittleEndian(result);
        boolean allZero = true;
        for (byte v : out) {
            if (v != 0) { allZero = false; break; }
        }
        Arrays.fill(k, (byte) 0);
        if (allZero) {
            throw new SecurityException("X25519 produced all-zero output (small-order peer key)");
        }
        return out;
    }

    private static BigInteger decodeLittleEndian(byte[] b) {
        byte[] be = new byte[b.length];
        for (int i = 0; i < b.length; i++) {
            be[i] = b[b.length - 1 - i];
        }
        return new BigInteger(1, be);
    }

    private static byte[] encodeLittleEndian(BigInteger v) {
        byte[] be = v.toByteArray();
        byte[] out = new byte[32];
        int n = Math.min(be.length, 32);
        for (int i = 0; i < n; i++) {
            out[i] = be[be.length - 1 - i];
        }
        return out;
    }

    // ------------------------------------------------------------- primitives

    static byte[] sha256(byte[]... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (byte[] part : parts) {
                md.update(part);
            }
            return md.digest();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static byte[] hmacSha256(byte[] key, byte[]... parts) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            for (byte[] part : parts) {
                mac.update(part);
            }
            return mac.doFinal();
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    /**
     * Noise HKDF: temp = HMAC(salt, ikm); out1 = HMAC(temp, 0x01);
     * out2 = HMAC(temp, out1 || 0x02); out3 = HMAC(temp, out2 || 0x03).
     */
    static byte[][] hkdf(byte[] salt, byte[] ikm, int outputs) {
        byte[] temp = hmacSha256(salt, ikm);
        byte[][] out = new byte[outputs][];
        byte[] prev = new byte[0];
        for (int i = 0; i < outputs; i++) {
            out[i] = hmacSha256(temp, prev, new byte[]{(byte) (i + 1)});
            prev = out[i];
        }
        Arrays.fill(temp, (byte) 0);
        return out;
    }

    /** Noise AESGCM nonce: 32 zero bits followed by the 64-bit BE counter. */
    private static byte[] nonceBytes(long n) {
        byte[] iv = new byte[12];
        for (int i = 0; i < 8; i++) {
            iv[11 - i] = (byte) (n >>> (8 * i));
        }
        return iv;
    }

    static byte[] aesGcmEncrypt(byte[] key, long nonce, byte[] ad, byte[] plain) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_LEN * 8, nonceBytes(nonce)));
            if (ad != null && ad.length > 0) {
                cipher.updateAAD(ad);
            }
            return cipher.doFinal(plain);
        } catch (Exception e) {
            throw new IllegalStateException("AES-GCM encrypt failed", e);
        }
    }

    static byte[] aesGcmDecrypt(byte[] key, long nonce, byte[] ad, byte[] cipherText)
            throws SecurityException {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_LEN * 8, nonceBytes(nonce)));
            if (ad != null && ad.length > 0) {
                cipher.updateAAD(ad);
            }
            return cipher.doFinal(cipherText);
        } catch (Exception e) {
            throw new SecurityException("AES-GCM decrypt/authentication failed", e);
        }
    }

    // --------------------------------------------------------- SymmetricState

    private static final class SymmetricState {
        private byte[] h;
        private byte[] ck;
        private byte[] k; // null until first MixKey
        private long n;

        SymmetricState() {
            byte[] name = PROTOCOL_NAME.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            if (name.length <= HASH_LEN) {
                h = new byte[HASH_LEN];
                System.arraycopy(name, 0, h, 0, name.length);
            } else {
                h = sha256(name);
            }
            ck = h.clone();
            // MixHash(empty prologue)
            mixHash(new byte[0]);
        }

        void mixHash(byte[] data) {
            h = sha256(h, data);
        }

        void mixKey(byte[] ikm) {
            byte[][] out = hkdf(ck, ikm, 2);
            ck = out[0];
            k = out[1]; // HASHLEN == 32, no truncation needed
            n = 0;
        }

        byte[] encryptAndHash(byte[] plain) {
            byte[] cipherText = (k == null) ? plain.clone()
                    : aesGcmEncrypt(k, n++, h, plain);
            mixHash(cipherText);
            return cipherText;
        }

        byte[] decryptAndHash(byte[] cipherText) throws SecurityException {
            byte[] plain = (k == null) ? cipherText.clone()
                    : aesGcmDecrypt(k, n++, h, cipherText);
            mixHash(cipherText);
            return plain;
        }

        byte[][] split() {
            return hkdf(ck, new byte[0], 2);
        }
    }

    // -------------------------------------------------------------- Handshake

    /** XX initiator handshake. One instance per connection; not thread-safe. */
    public static final class Handshake {
        private final SymmetricState state = new SymmetricState();
        private final byte[] staticPriv;
        private final byte[] staticPub;
        private byte[] ephemeralPriv;
        private byte[] ephemeralPub;
        private byte[] remoteEphemeral;
        private byte[] remoteStatic;
        private int step;

        /** Creates a handshake with a fresh ephemeral static key pair. */
        public Handshake() {
            byte[][] kp = generateKeyPair();
            this.staticPriv = kp[0];
            this.staticPub = kp[1];
        }

        /** Message 1: {@code -> e} plus encrypted (empty) payload. */
        public byte[] writeMessage1(byte[] payload) {
            if (step != 0) throw new IllegalStateException("handshake step");
            byte[][] kp = generateKeyPair();
            ephemeralPriv = kp[0];
            ephemeralPub = kp[1];
            state.mixHash(ephemeralPub);
            byte[] encPayload = state.encryptAndHash(payload == null ? new byte[0] : payload);
            step = 1;
            return concat(ephemeralPub, encPayload);
        }

        /**
         * Message 2: {@code <- e, ee, s, es}. Returns the decrypted payload
         * (the Muse gateway sends e.g. a "confidential" marker for CVM here).
         */
        public byte[] readMessage2(byte[] message) throws SecurityException {
            if (step != 1) throw new IllegalStateException("handshake step");
            if (message == null || message.length < 32 + 32 + TAG_LEN) {
                throw new SecurityException("Noise msg2 too short");
            }
            remoteEphemeral = Arrays.copyOfRange(message, 0, 32);
            state.mixHash(remoteEphemeral);
            state.mixKey(x25519(ephemeralPriv, remoteEphemeral)); // ee
            byte[] encStatic = Arrays.copyOfRange(message, 32, 32 + 32 + TAG_LEN);
            remoteStatic = state.decryptAndHash(encStatic);       // s
            if (remoteStatic.length != 32) {
                throw new SecurityException("Noise msg2 bad remote static key");
            }
            state.mixKey(x25519(ephemeralPriv, remoteStatic));    // es
            byte[] encPayload = Arrays.copyOfRange(message, 32 + 32 + TAG_LEN, message.length);
            byte[] payload = state.decryptAndHash(encPayload);
            step = 2;
            return payload;
        }

        /** Message 3: {@code -> s, se} plus encrypted (empty) payload. */
        public byte[] writeMessage3(byte[] payload) {
            if (step != 2) throw new IllegalStateException("handshake step");
            byte[] encStatic = state.encryptAndHash(staticPub);   // s
            state.mixKey(x25519(staticPriv, remoteEphemeral));    // se
            byte[] encPayload = state.encryptAndHash(payload == null ? new byte[0] : payload);
            step = 3;
            return concat(encStatic, encPayload);
        }

        /** Splits into transport keys; initiator sends with k1, receives k2. */
        public Transport toTransport() {
            if (step != 3) throw new IllegalStateException("handshake not finished");
            byte[][] keys = state.split();
            step = 4;
            return new Transport(keys[0], keys[1]);
        }

        public byte[] remoteStaticKey() {
            return remoteStatic == null ? null : remoteStatic.clone();
        }
    }

    // -------------------------------------------------------------- Transport

    /**
     * Stateless transport (like snow's StatelessTransportState): the caller
     * owns the monotonically increasing send/recv nonces, starting at 0.
     * Associated data is empty, per the Noise transport definition.
     */
    public static final class Transport {
        private final byte[] sendKey;
        private final byte[] recvKey;

        Transport(byte[] sendKey, byte[] recvKey) {
            this.sendKey = sendKey;
            this.recvKey = recvKey;
        }

        public byte[] encrypt(long nonce, byte[] plain) {
            return aesGcmEncrypt(sendKey, nonce, null, plain);
        }

        public byte[] decrypt(long nonce, byte[] cipherText) throws SecurityException {
            return aesGcmDecrypt(recvKey, nonce, null, cipherText);
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
