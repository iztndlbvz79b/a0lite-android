package ai.agentzero.a0lite;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Where connector tokens live (item 20): a Keystore-wrapped file. One AES/GCM key is
 * generated in the Android Keystore (non-exportable) and encrypts the whole store; the
 * file under filesDir holds only ciphertext. Python reaches this class over Chaquopy
 * (static put/get/delete/keys), and nothing else reads the file. Values are never
 * returned to the model, never logged, and the file is excluded from Android backup.
 *
 * The Python side (extensions/connectors.py) stores only the secret's KEY in its
 * connectors.json — never the value — so deleting a connector deletes its secret here.
 */
public final class Secrets {

    private static final String KEY_ALIAS = "a0lite-secrets";
    private static final String FILE = "secrets.bin";
    private static final Object LOCK = new Object();
    private static Map<String, String> cache;
    private static Context app; // the application context, set once from MainActivity

    private Secrets() {
    }

    /** Called once from MainActivity.onCreate; Python's backend uses the same process. */
    public static void init(Context context) {
        if (app == null && context != null) {
            app = context.getApplicationContext();
        }
    }

    // --- The surface Python calls (Chaquopy: static, no Context argument needed) --------------

    public static void put(String key, String value) {
        if (app == null || key == null || key.isEmpty() || value == null) {
            return;
        }
        synchronized (LOCK) {
            Map<String, String> values = load();
            values.put(key, value);
            save(values);
        }
    }

    public static String get(String key) {
        if (app == null || key == null) {
            return null;
        }
        synchronized (LOCK) {
            return load().get(key);
        }
    }

    public static void delete(String key) {
        if (app == null || key == null) {
            return;
        }
        synchronized (LOCK) {
            Map<String, String> values = load();
            if (values.remove(key) != null) {
                save(values);
            }
        }
    }

    public static String[] keys() {
        if (app == null) {
            return new String[0];
        }
        synchronized (LOCK) {
            List<String> names = new ArrayList<>(load().keySet());
            return names.toArray(new String[0]);
        }
    }

    // --- The encrypted file -------------------------------------------------------------------

    private static File file() {
        return new File(app.getFilesDir(), FILE);
    }

    private static Map<String, String> load() {
        if (cache != null) {
            return cache;
        }
        Map<String, String> values = new HashMap<>();
        try {
            File f = file();
            if (f.exists()) {
                byte[] blob = Files.readAllBytes(Paths.get(f.getAbsolutePath()));
                if (blob.length > 12) {
                    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                    cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, blob, 0, 12));
                    byte[] plain = cipher.doFinal(blob, 12, blob.length - 12);
                    for (String line : new String(plain, StandardCharsets.UTF_8).split("\n")) {
                        int at = line.indexOf('=');
                        if (at > 0) {
                            values.put(line.substring(0, at), line.substring(at + 1));
                        }
                    }
                }
            }
        } catch (Exception e) {
            // A store that cannot be opened (new phone, restored file, Keystore reset) starts
            // empty: the connectors keep working, their auth needs to be entered again.
            Log.w("a0lite-secrets", "secret store unreadable, starting empty");
            values = new HashMap<>();
        }
        cache = values;
        return values;
    }

    private static void save(Map<String, String> values) {
        try {
            StringBuilder plain = new StringBuilder();
            for (Map.Entry<String, String> entry : values.entrySet()) {
                plain.append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
            }
            byte[] data = plain.toString().getBytes(StandardCharsets.UTF_8);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] nonce;
            byte[] blob;
            try {
                // AndroidKeyStore AES keys are created with randomized encryption required:
                // the Keystore generates the IV, and init() with a caller-supplied IV on
                // ENCRYPT_MODE throws InvalidAlgorithmParameterException. getIV() is that
                // generated (12-byte) nonce, written as the file prefix for decryption.
                cipher.init(Cipher.ENCRYPT_MODE, key());
                nonce = cipher.getIV();
                blob = cipher.doFinal(data);
            } catch (Exception first) {
                // the stored key can no longer encrypt (invalidated or a foreign entry):
                // a fresh key rewrites the whole store from the in-memory values
                Log.w("a0lite-secrets", "secret key unusable, regenerating: " + first);
                resetKey();
                cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key());
                nonce = cipher.getIV();
                blob = cipher.doFinal(data);
            }
            byte[] out = new byte[nonce.length + blob.length];
            System.arraycopy(nonce, 0, out, 0, nonce.length);
            System.arraycopy(blob, 0, out, nonce.length, blob.length);
            Files.write(Paths.get(file().getAbsolutePath()), out);
            cache = values;
        } catch (Exception e) {
            Log.e("a0lite-secrets", "could not save the secret store: " + e);
            cache = null;
        }
    }

    private static void resetKey() {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS);
            }
        } catch (Exception ignored) {
        }
    }

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        java.security.Key existing = ks.getKey(KEY_ALIAS, null);
        if (existing instanceof SecretKey) {
            return (SecretKey) existing;
        }
        // minSdk 26: KeyGenParameterSpec is always available. The key never leaves the Keystore.
        android.security.keystore.KeyGenParameterSpec spec =
                new android.security.keystore.KeyGenParameterSpec.Builder(KEY_ALIAS,
                        android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
                                | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build();
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(spec);
        return generator.generateKey();
    }
}
