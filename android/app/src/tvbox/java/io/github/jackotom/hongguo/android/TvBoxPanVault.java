package io.github.jackotom.hongguo.android;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Security;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Hardware-backed AndroidKeyStore AES-256-GCM vault for TVBox cloud-drive credentials
 *  and WebDAV sync passwords. Authenticates the scope (provider/feature key) as GCM AAD.
 *  Transparently reads legacy plaintext entries so existing logins migrate without data loss. */
final class TvBoxPanVault {
    private static final String ALIAS = "hongguo_tvbox_pan_v1";
    static final String PREFIX = "v1:gcm:";
    private static final SecureRandom RNG = new SecureRandom();

    /** Package-private test seam for host JVM unit tests where AndroidKeyStore is absent. */
    static volatile SecretKey testKeyOverride;
    private static volatile SecretKey hostJvmEphemeralKey;

    private TvBoxPanVault() {}

    static boolean isSealed(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    static String seal(String plaintext, String scope) throws Exception {
        if (plaintext == null || plaintext.isEmpty()) return "";
        String aad = scope == null ? "" : scope;
        SecretKey key = resolveKey();
        boolean useKeyStoreIv = isUsingAndroidKeyStore();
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
        if (!isSealed(stored)) {
            // Legacy plaintext value from pre-0.13.20 installs
            return stored;
        }
        String body = stored.substring(PREFIX.length());
        String[] parts = body.split(":", -1);
        if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            throw new IllegalArgumentException("Malformed vault payload");
        }
        byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
        byte[] ct = Base64.decode(parts[1], Base64.NO_WRAP);
        String aad = scope == null ? "" : scope;
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, resolveKey(), new GCMParameterSpec(128, iv));
        if (!aad.isEmpty()) cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
    }

    private static boolean isUsingAndroidKeyStore() {
        return testKeyOverride == null && Security.getProvider("AndroidKeyStore") != null;
    }

    private static SecretKey resolveKey() throws Exception {
        SecretKey override = testKeyOverride;
        if (override != null) return override;
        if (Security.getProvider("AndroidKeyStore") != null) {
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
