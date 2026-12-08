package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Security;
import java.util.Arrays;
import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Hardware-backed AndroidKeyStore AES-256-GCM vault (API 23+) with Encrypt-then-MAC
 *  AES-256-CBC + HMAC-SHA256 fallback for Android 5.0-5.1 (API 21-22).
 *  Authenticates the scope (provider/feature key) as AAD.
 *  Transparently reads legacy plaintext entries so existing logins migrate without data loss. */
final class TvBoxPanVault {
    private static final String ALIAS = "hongguo_tvbox_pan_v1";
    static final String PREFIX = "v1:gcm:";
    static final String LEGACY_PREFIX = "v0:cbc:";
    private static final SecureRandom RNG = new SecureRandom();

    /** Package-private test seam for host JVM unit tests where AndroidKeyStore is absent. */
    static volatile SecretKey testKeyOverride;
    private static volatile SecretKey hostJvmEphemeralKey;
    private static volatile File legacyKeyDir;

    private TvBoxPanVault() {}

    static void init(Context context) {
        if (context != null) {
            legacyKeyDir = new File(context.getApplicationContext().getFilesDir(), ".vault");
        }
    }

    static void initKeyDirectory(File dir) {
        legacyKeyDir = dir;
    }

    static boolean isSealed(String value) {
        return value != null && (value.startsWith(PREFIX) || value.startsWith(LEGACY_PREFIX));
    }

    private static boolean canUseKeyStore() {
        return testKeyOverride == null && Build.VERSION.SDK_INT >= 23 && Security.getProvider("AndroidKeyStore") != null;
    }

    private static boolean useLegacyCipher() {
        return testKeyOverride == null && Build.VERSION.SDK_INT > 0 && Build.VERSION.SDK_INT < 23;
    }

    static String seal(String plaintext, String scope) throws Exception {
        if (plaintext == null || plaintext.isEmpty()) return "";
        String aad = scope == null ? "" : scope;
        if (useLegacyCipher()) {
            return sealLegacy(plaintext, aad);
        }
        SecretKey key = resolveKey();
        boolean useKeyStoreIv = canUseKeyStore();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        if (useKeyStoreIv) {
            // AndroidKeyStore requires randomized IV generation (caller-provided IV is rejected)
            cipher.init(Cipher.ENCRYPT_MODE, key);
        } else {
            byte[] iv = new byte[12];
            RNG.nextBytes(iv);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        }
        if (!aad.isEmpty()) cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        byte[] iv = cipher.getIV();
        return PREFIX
            + Base64.encodeToString(iv, Base64.NO_WRAP)
            + ":"
            + Base64.encodeToString(ct, Base64.NO_WRAP);
    }

    static String open(String stored, String scope) throws Exception {
        if (stored == null || stored.isEmpty()) return "";
        String aad = scope == null ? "" : scope;
        if (stored.startsWith(LEGACY_PREFIX)) {
            return openLegacy(stored, aad);
        }
        if (!stored.startsWith(PREFIX)) {
            // Legacy plaintext value from pre-0.13.20 installs
            return stored;
        }
        if (useLegacyCipher()) {
            throw new IllegalArgumentException("API 21-22 cannot decrypt API 23+ KeyStore payload");
        }
        String body = stored.substring(PREFIX.length());
        String[] parts = body.split(":", -1);
        if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            throw new IllegalArgumentException("Malformed vault payload");
        }
        byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
        byte[] ct = Base64.decode(parts[1], Base64.NO_WRAP);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, resolveKey(), new GCMParameterSpec(128, iv));
        if (!aad.isEmpty()) cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
    }

    static String sealLegacy(String plaintext, String scope) throws Exception {
        byte[] material = legacyKeyMaterial();
        byte[] encKey = Arrays.copyOfRange(material, 0, 32);
        byte[] macKey = Arrays.copyOfRange(material, 32, 64);
        byte[] iv = new byte[16];
        RNG.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(encKey, "AES"), new IvParameterSpec(iv));
        byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        byte[] aadBytes = (scope == null ? "" : scope).getBytes(StandardCharsets.UTF_8);
        byte[] tag = computeMac(macKey, aadBytes, iv, ct);
        return LEGACY_PREFIX
            + Base64.encodeToString(iv, Base64.NO_WRAP)
            + ":"
            + Base64.encodeToString(ct, Base64.NO_WRAP)
            + ":"
            + Base64.encodeToString(tag, Base64.NO_WRAP);
    }

    static String openLegacy(String stored, String scope) throws Exception {
        if (stored == null || !stored.startsWith(LEGACY_PREFIX)) {
            throw new IllegalArgumentException("Malformed legacy vault payload");
        }
        String[] parts = stored.substring(LEGACY_PREFIX.length()).split(":", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
            throw new IllegalArgumentException("Malformed legacy vault payload");
        }
        byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
        byte[] ct = Base64.decode(parts[1], Base64.NO_WRAP);
        byte[] tag = Base64.decode(parts[2], Base64.NO_WRAP);
        if (iv.length != 16 || ct.length == 0 || tag.length != 32) {
            throw new IllegalArgumentException("Malformed legacy vault payload");
        }
        byte[] material = legacyKeyMaterial();
        byte[] encKey = Arrays.copyOfRange(material, 0, 32);
        byte[] macKey = Arrays.copyOfRange(material, 32, 64);
        byte[] aadBytes = (scope == null ? "" : scope).getBytes(StandardCharsets.UTF_8);
        byte[] expected = computeMac(macKey, aadBytes, iv, ct);
        if (!MessageDigest.isEqual(expected, tag)) {
            throw new BadPaddingException("Vault MAC verification failed");
        }
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(encKey, "AES"), new IvParameterSpec(iv));
        return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
    }

    private static synchronized byte[] legacyKeyMaterial() throws IOException {
        File dir = legacyKeyDir;
        if (dir == null) throw new IllegalStateException("低版本网盘凭据目录未初始化");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("凭据目录创建失败");
        File file = new File(dir, ALIAS + ".key");
        if (file.isFile() && file.length() == 64) {
            byte[] data = new byte[64];
            try (FileInputStream in = new FileInputStream(file)) {
                int off = 0, n;
                while (off < 64 && (n = in.read(data, off, 64 - off)) > 0) off += n;
                if (off == 64) return data;
            }
        }
        byte[] fresh = new byte[64];
        RNG.nextBytes(fresh);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(fresh);
            out.getFD().sync();
        }
        file.setReadable(false, false); file.setReadable(true, true);
        file.setWritable(false, false); file.setWritable(true, true);
        return fresh;
    }

    private static byte[] computeMac(byte[] macKey, byte[] aadBytes, byte[] iv, byte[] ct) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(macKey, "HmacSHA256"));
        mac.update((byte) (aadBytes.length >>> 24));
        mac.update((byte) (aadBytes.length >>> 16));
        mac.update((byte) (aadBytes.length >>> 8));
        mac.update((byte) aadBytes.length);
        mac.update(aadBytes);
        mac.update(iv);
        mac.update(ct);
        return mac.doFinal();
    }

    private static SecretKey resolveKey() throws Exception {
        SecretKey override = testKeyOverride;
        if (override != null) return override;
        if (Build.VERSION.SDK_INT >= 23 && Security.getProvider("AndroidKeyStore") != null) {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(ALIAS)) {
                return (SecretKey) ks.getKey(ALIAS, null);
            }
            KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
            return gen.generateKey();
        }
        // Host JVM unit tests only (AndroidKeyStore provider does not exist outside Android)
        SecretKey ephem = hostJvmEphemeralKey;
        if (ephem != null) return ephem;
        synchronized (TvBoxPanVault.class) {
            if (hostJvmEphemeralKey == null) {
                KeyGenerator gen = KeyGenerator.getInstance("AES");
                gen.init(256);
                hostJvmEphemeralKey = gen.generateKey();
            }
            return hostJvmEphemeralKey;
        }
    }
}
