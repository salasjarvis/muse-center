package com.musecenter.cardkeyadmin;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** 登录令牌用 Android Keystore 的 AES-GCM 密钥加密后保存，明文不落盘 */
public class SecureStore {
    private static final String PREF = Guard.s(324508750,126,39,189,94,117,114);
    private static final String ALIAS = Guard.s(324508751,180,147,186,54,82,223,164,218,203,177,178,237,163,200,20,93,31);

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance(Guard.s(324508752,227,245,182,199,90,56,102,246,228,26,255,51,117,104,252));
        ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, Guard.s(324508753,93,233,184,206,106,228,132,8,2,96,203,128,42,236,90));
            kg.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build());
            return kg.generateKey();
        }
        return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
    }

    /** 加密令牌 prefs 名：覆盖升级清理时必须保留（账号登录数据）。 */
    static String prefName() { return PREF; }

    public static void put(Context ctx, String name, String value) {
        try {
            Cipher cipher = Cipher.getInstance(Guard.s(324508754,63,161,235,137,17,185,35,203,2,72,32,3,104,119,57,38,174));
            cipher.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = cipher.getIV();
            byte[] enc = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            sp.edit()
              .putString(name + "_iv", Base64.encodeToString(iv, Base64.NO_WRAP))
              .putString(name, Base64.encodeToString(enc, Base64.NO_WRAP))
              .apply();
        } catch (Exception ignored) { }
    }

    public static String get(Context ctx, String name) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            String iv = sp.getString(name + "_iv", null);
            String enc = sp.getString(name, null);
            if (iv == null || enc == null) return "";
            Cipher cipher = Cipher.getInstance(Guard.s(324508754,63,161,235,137,17,185,35,203,2,72,32,3,104,119,57,38,174));
            cipher.init(Cipher.DECRYPT_MODE, key(),
                    new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
            return new String(cipher.doFinal(Base64.decode(enc, Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }

    public static void clear(Context ctx, String name) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
           .remove(name).remove(name + "_iv").apply();
    }
}
