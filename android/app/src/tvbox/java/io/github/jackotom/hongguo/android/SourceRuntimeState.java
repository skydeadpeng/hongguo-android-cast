package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Private per-source state: authenticated ciphertext only reaches disk.
 *  Uses AndroidKeyStore AES-256-GCM on API 23+ and Encrypt-then-MAC AES-256-CBC + HMAC-SHA256 on API 21-22. */
final class SourceRuntimeState {
    private static final String KEY_ALIAS="hongguo-source-state-aes-v1";
    private static final String LEGACY_PREFIX="v0:";
    private static final SecureRandom RNG=new SecureRandom();
    private static volatile File legacyKeyDir;
    private final SharedPreferences preferences;
    private final String source;
    SourceRuntimeState(Context context, String source) {
        Context app=context.getApplicationContext();
        if (legacyKeyDir==null && app!=null) legacyKeyDir=new File(app.getFilesDir(),".vault");
        preferences=(app==null?context:app).getSharedPreferences("android-source-state-v1",Context.MODE_PRIVATE);
        this.source=source;
    }
    static void init(Context context) {
        if (context!=null) legacyKeyDir=new File(context.getApplicationContext().getFilesDir(),".vault");
    }
    private String location(String key) throws Exception {
        return SourceRuntimeSupport.hex(SourceRuntimeSupport.digest("SHA-256",(source+"\0"+key).getBytes(StandardCharsets.UTF_8)));
    }
    private static synchronized Key key(boolean create) throws Exception {
        if (Build.VERSION.SDK_INT<23) throw new UnsupportedOperationException("AndroidKeyStore AES requires API 23+");
        KeyStore keys=KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        Key key=keys.getKey(KEY_ALIAS,null);
        if (key==null && create) {
            KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            key=generator.generateKey();
        }
        return key;
    }
    private static synchronized byte[] legacyKeyMaterial() throws IOException {
        File dir=legacyKeyDir;
        if (dir==null) throw new IllegalStateException("来源低版本密钥目录未初始化");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("来源密钥目录创建失败");
        File file=new File(dir,KEY_ALIAS+".key");
        if (file.isFile() && file.length()==64) {
            byte[] data=new byte[64];
            try (FileInputStream in=new FileInputStream(file)) {
                int off=0,n;
                while (off<64 && (n=in.read(data,off,64-off))>0) off+=n;
                if (off==64) return data;
            }
        }
        byte[] fresh=new byte[64];
        RNG.nextBytes(fresh);
        try (FileOutputStream out=new FileOutputStream(file)) {
            out.write(fresh);
            out.getFD().sync();
        }
        file.setReadable(false,false); file.setReadable(true,true);
        file.setWritable(false,false); file.setWritable(true,true);
        return fresh;
    }
    private static byte[] computeMac(byte[] macKey,byte[] aad,byte[] iv,byte[] ct) throws Exception {
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(macKey,"HmacSHA256"));
        mac.update((byte)(aad.length>>>24)); mac.update((byte)(aad.length>>>16));
        mac.update((byte)(aad.length>>>8)); mac.update((byte)aad.length);
        mac.update(aad); mac.update(iv); mac.update(ct);
        return mac.doFinal();
    }
    String load(String name) throws Exception {
        String id=location(name);
        String text=preferences.getString(id,"");
        if (text.isEmpty()) return "";
        if (text.startsWith(LEGACY_PREFIX)) {
            try {
                byte[] sealed=SourceRuntimeSupport.unbase64(text.substring(LEGACY_PREFIX.length()));
                if (sealed.length<49 || sealed.length>1024*1024+64) return "";
                byte[] iv=Arrays.copyOfRange(sealed,0,16);
                byte[] tag=Arrays.copyOfRange(sealed,sealed.length-32,sealed.length);
                byte[] ct=Arrays.copyOfRange(sealed,16,sealed.length-32);
                byte[] material=legacyKeyMaterial();
                byte[] expected=computeMac(Arrays.copyOfRange(material,32,64),id.getBytes(StandardCharsets.US_ASCII),iv,ct);
                if (!MessageDigest.isEqual(expected,tag)) return "";
                Cipher cipher=Cipher.getInstance("AES/CBC/PKCS5Padding");
                cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(Arrays.copyOfRange(material,0,32),"AES"),new IvParameterSpec(iv));
                return new String(cipher.doFinal(ct),StandardCharsets.UTF_8);
            } catch (Exception corrupt) { return ""; }
        }
        if (Build.VERSION.SDK_INT<23) return "";
        Key key=key(false);
        if (key==null) return "";
        try {
            byte[] sealed=SourceRuntimeSupport.unbase64(text);
            if (sealed.length<28 || sealed.length>1024*1024+28) return "";
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,sealed,0,12));
            cipher.updateAAD(id.getBytes(StandardCharsets.US_ASCII));
            return new String(cipher.doFinal(sealed,12,sealed.length-12),StandardCharsets.UTF_8);
        } catch (Exception corrupt) { return ""; }
    }
    void save(String name,String value) throws Exception {
        String id=location(name);
        byte[] plain=value.getBytes(StandardCharsets.UTF_8);
        if (plain.length>1024*1024) throw new IOException("来源状态过大");
        if (plain.length==0) {
            if (!preferences.edit().remove(id).commit()) throw new IOException("来源状态未能删除");
            return;
        }
        if (Build.VERSION.SDK_INT<23) {
            byte[] material=legacyKeyMaterial();
            byte[] iv=new byte[16];
            RNG.nextBytes(iv);
            Cipher cipher=Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(Arrays.copyOfRange(material,0,32),"AES"),new IvParameterSpec(iv));
            byte[] ct=cipher.doFinal(plain);
            byte[] tag=computeMac(Arrays.copyOfRange(material,32,64),id.getBytes(StandardCharsets.US_ASCII),iv,ct);
            byte[] sealed=new byte[iv.length+ct.length+tag.length];
            System.arraycopy(iv,0,sealed,0,iv.length);
            System.arraycopy(ct,0,sealed,iv.length,ct.length);
            System.arraycopy(tag,0,sealed,iv.length+ct.length,tag.length);
            if (!preferences.edit().putString(id,LEGACY_PREFIX+SourceRuntimeSupport.base64(sealed)).commit())
                throw new IOException("来源状态未能保存");
            return;
        }
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,key(true));
        cipher.updateAAD(id.getBytes(StandardCharsets.US_ASCII));
        byte[] iv=cipher.getIV(), encrypted=cipher.doFinal(plain);
        if (iv.length!=12) throw new IOException("来源状态加密格式无效");
        byte[] sealed=Arrays.copyOf(iv,iv.length+encrypted.length);
        System.arraycopy(encrypted,0,sealed,iv.length,encrypted.length);
        if (!preferences.edit().putString(id,SourceRuntimeSupport.base64(sealed)).commit())
            throw new IOException("来源状态未能保存");
    }
}
