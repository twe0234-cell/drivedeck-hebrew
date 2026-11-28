package il.carvoice.he;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;

import java.security.KeyStore;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Voice 10: the hidur-hastam upload key (VOICE_INBOX_SECRET). Entered once in the assistant's settings, kept
 * AES-GCM encrypted in the app's private prefs with a key that never leaves the Android Keystore. Never in the
 * APK, the repo or a log line. allowBackup is off, so it does not leave the unit either.
 */
final class Secret {
    private static final String ALIAS = "hidur_upload_key", PREFS = "outbox", KEY = "upload_key";

    static boolean has(Context c) {
        return c.getSharedPreferences(PREFS, 0).getString(KEY, null) != null;
    }

    static boolean save(Context c, String plain) {
        try {
            Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
            ci.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = ci.getIV();
            byte[] ct = ci.doFinal(plain.trim().getBytes("UTF-8"));
            String v = Base64.getEncoder().encodeToString(iv) + ":" + Base64.getEncoder().encodeToString(ct);
            return c.getSharedPreferences(PREFS, 0).edit().putString(KEY, v).commit();
        } catch (Throwable e) {
            Log.w(Commands.TAG, "upload key: could not store (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    static String load(Context c) {
        String v = c.getSharedPreferences(PREFS, 0).getString(KEY, null);
        if (v == null) return null;
        try {
            int k = v.indexOf(':');
            byte[] iv = Base64.getDecoder().decode(v.substring(0, k));
            byte[] ct = Base64.getDecoder().decode(v.substring(k + 1));
            Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
            ci.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            return new String(ci.doFinal(ct), "UTF-8");
        } catch (Throwable e) {
            Log.w(Commands.TAG, "upload key: could not read (" + e.getClass().getSimpleName() + ")");
            return null;
        }
    }

    static void clear(Context c) {
        c.getSharedPreferences(PREFS, 0).edit().putString(KEY, null).commit();
    }

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return (SecretKey) ks.getKey(ALIAS, null);
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return g.generateKey();
    }
}
