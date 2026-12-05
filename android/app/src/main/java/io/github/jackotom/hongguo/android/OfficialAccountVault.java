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
import java.security.UnrecoverableKeyException;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Official sessions use a new key, never the retired self-hosted token alias. */
final class OfficialAccountVault implements OfficialSessionStore.Vault {
    private static final String ALIAS="hongguo_official_session_v1";
    private static final byte[] AAD="hongguo:official-account:session:v1".getBytes(StandardCharsets.UTF_8);
    private static final String LEGACY_PREFIX="v0:";
    private static final SecureRandom RANDOM=new SecureRandom();
    private static volatile File legacyKeyDir;
    private final String alias;
    private final byte[] aad;
    OfficialAccountVault(){this(ALIAS,AAD);}
    /** Each credential kind owns its key alias and associated data, so slots never share a secret. */
    OfficialAccountVault(String alias, byte[] aad){if(alias==null||alias.isEmpty()||aad==null||aad.length==0)throw new IllegalArgumentException("凭据保险箱参数无效");this.alias=alias;this.aad=aad;}
    static void init(Context context){if(context!=null)legacyKeyDir=new File(context.getApplicationContext().getFilesDir(),".vault");}
    static void initKeyDirectory(File dir){legacyKeyDir=dir;}
    private SecretKey key()throws Exception {
        if (Build.VERSION.SDK_INT < 23) throw new UnsupportedOperationException("AndroidKeyStore AES requires API 23+");
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
        if(store.containsAlias(alias)){
            // A key invalidated by a screen-lock or biometric change is permanently unrecoverable; without this
            // branch every later login would fail until the user wiped the app data.
            try{SecretKey existing=(SecretKey)store.getKey(alias,null);if(existing!=null)return existing;AccountLog.warn("official_account_keystore_key_missing");}
            catch(UnrecoverableKeyException broken){AccountLog.warn("official_account_keystore_key_unrecoverable");}
            try{store.deleteEntry(alias);}catch(Exception ignored){}
        }
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");generator.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());return generator.generateKey();
    }
    private synchronized byte[] legacyKeyMaterial() throws IOException {
        File dir = legacyKeyDir;
        if (dir == null) throw new IllegalStateException("低版本凭据目录未初始化");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("凭据目录创建失败");
        File file = new File(dir, alias.replaceAll("[^A-Za-z0-9._-]", "_") + ".key");
        if (file.isFile() && file.length() == 64) {
            byte[] data = new byte[64];
            try (FileInputStream in = new FileInputStream(file)) {
                int off = 0, n;
                while (off < 64 && (n = in.read(data, off, 64 - off)) > 0) off += n;
                if (off == 64) return data;
            }
        }
        byte[] fresh = new byte[64];
        RANDOM.nextBytes(fresh);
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
        mac.update((byte) (aadBytes.length >>> 24)); mac.update((byte) (aadBytes.length >>> 16));
        mac.update((byte) (aadBytes.length >>> 8)); mac.update((byte) aadBytes.length);
        mac.update(aadBytes);
        mac.update(iv);
        mac.update(ct);
        return mac.doFinal();
    }
    String sealLegacy(String value) throws Exception {
        byte[] material = legacyKeyMaterial();
        byte[] encKey = Arrays.copyOfRange(material, 0, 32);
        byte[] macKey = Arrays.copyOfRange(material, 32, 64);
        byte[] iv = new byte[16];
        RANDOM.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(encKey, "AES"), new IvParameterSpec(iv));
        byte[] ct = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        byte[] tag = computeMac(macKey, aad, iv, ct);
        return LEGACY_PREFIX + Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP) + ":" + Base64.encodeToString(tag, Base64.NO_WRAP);
    }
    String openLegacy(String value) throws Exception {
        if (value == null || !value.startsWith(LEGACY_PREFIX)) throw new IllegalArgumentException("官方账号凭据格式无效");
        String[] parts = value.split(":", -1);
        if (parts.length != 4) throw new IllegalArgumentException("官方账号凭据格式无效");
        byte[] iv = Base64.decode(parts[1], Base64.NO_WRAP);
        byte[] ct = Base64.decode(parts[2], Base64.NO_WRAP);
        byte[] tag = Base64.decode(parts[3], Base64.NO_WRAP);
        if (iv.length != 16 || ct.length == 0 || tag.length != 32) throw new IllegalArgumentException("官方账号凭据格式无效");
        byte[] material = legacyKeyMaterial();
        byte[] encKey = Arrays.copyOfRange(material, 0, 32);
        byte[] macKey = Arrays.copyOfRange(material, 32, 64);
        byte[] expected = computeMac(macKey, aad, iv, ct);
        if (!MessageDigest.isEqual(expected, tag)) throw new BadPaddingException("官方账号凭据校验失败");
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(encKey, "AES"), new IvParameterSpec(iv));
        return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
    }
    public String seal(String value)throws Exception {
        if (Build.VERSION.SDK_INT < 23) return sealLegacy(value);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key());cipher.updateAAD(aad);return Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP)+":"+Base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
    }
    public String open(String value)throws Exception {
        if (value != null && value.startsWith(LEGACY_PREFIX)) return openLegacy(value);
        if (Build.VERSION.SDK_INT < 23) throw new IllegalArgumentException("官方账号凭据格式无效");
        String[] parts=value.split(":",-1);if(parts.length!=2)throw new IllegalArgumentException("官方账号凭据格式无效");Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)));cipher.updateAAD(aad);return new String(cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
    }
}
