package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** The app-private preferences only receive ciphertext; origin/account are authenticated AAD. */
final class AccountTokenVault {
    private static final String ALIAS="hongguo_account_token_v1";
    static void init(Context context) { OfficialAccountVault.init(context); }
    private SecretKey key() throws Exception {
        if (Build.VERSION.SDK_INT < 23) throw new UnsupportedOperationException("AndroidKeyStore AES requires API 23+");
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
        if(store.containsAlias(ALIAS))return (SecretKey)store.getKey(ALIAS,null);
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
    String seal(String token,String scope) throws Exception {
        if (Build.VERSION.SDK_INT < 23) {
            return new OfficialAccountVault(ALIAS, scope.getBytes(StandardCharsets.UTF_8)).sealLegacy(token);
        }
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key());cipher.updateAAD(scope.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP)+":"+Base64.encodeToString(cipher.doFinal(token.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
    }
    String open(String encoded,String scope) throws Exception {
        if (encoded != null && encoded.startsWith("v0:")) {
            return new OfficialAccountVault(ALIAS, scope.getBytes(StandardCharsets.UTF_8)).openLegacy(encoded);
        }
        if (Build.VERSION.SDK_INT < 23) throw new IllegalArgumentException();
        String[] parts=encoded.split(":",-1);if(parts.length!=2)throw new IllegalArgumentException();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)));cipher.updateAAD(scope.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
    }
}
