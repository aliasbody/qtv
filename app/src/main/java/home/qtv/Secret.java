package home.qtv;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Encrypts the profiles' passwords with an AES key that lives in the Android Keystore and never leaves the device.
 *
 * <p>Stored form: {@link #PREFIX} + base64(iv || ciphertext + GCM tag). A value without the prefix is a password
 * saved in plain text by an older version: {@link #decrypt} returns it as it is, and {@link Store} saves it again
 * encrypted. If decryption fails (the Keystore was reset, or the preferences were copied from another device),
 * decrypt returns "" and the user types the password again; nothing else depends on it.
 */
final class Secret {
    static final String PREFIX = "qtv-enc1:";
    private static final String ALIAS = "qtv_passwords";
    private static final int IV_BYTES = 12, TAG_BITS = 128;

    private Secret() { }

    /** True for a value written by {@link #encrypt}. */
    static boolean isEncrypted(String stored) { return stored != null && stored.startsWith(PREFIX); }

    /**
     * The stored form of `plain`; "" stays "". Null when the Keystore cannot be used (some broken devices): the caller
     * then keeps the value as it was, so a password is never lost, and tries again on the next save.
     */
    static String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV();
            byte[] body = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + body.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(body, 0, all, iv.length, body.length);
            return PREFIX + Base64.encodeToString(all, Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    /** The password from its stored form: decrypted, or as it is when it was saved in plain text; "" on failure. */
    static String decrypt(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        if (!isEncrypted(stored)) return stored;
        try {
            byte[] all = Base64.decode(stored.substring(PREFIX.length()), Base64.NO_WRAP);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, all, 0, IV_BYTES));
            return new String(c.doFinal(all, IV_BYTES, all.length - IV_BYTES), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** The Keystore key, created on first use. */
    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return g.generateKey();
    }
}
