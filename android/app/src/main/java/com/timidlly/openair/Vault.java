package com.timidlly.openair;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import com.timidlly.openair.core.Store;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Keeps API keys and sign-ins in the app's database, encrypted with a key that never leaves Android's Keystore.
 * An update of the app keeps both, so nothing has to be entered again.
 */
final class Vault {
    /** The same name as in version 0.1. With another one, everything saved before could not be opened any more. */
    private static final String ALIAS = "openair-vault";
    private final Store store;

    Vault(Context context, Store store) {
        this.store = store;
        // Version 0.1 kept the encrypted values in a file of their own. They move over as they are.
        SharedPreferences old = context.getSharedPreferences("vault", Context.MODE_PRIVATE);
        for (Map.Entry<String, ?> e : old.getAll().entrySet()) {
            if (!(e.getValue() instanceof String)) continue;
            if (store.sealed(e.getKey()).isEmpty()) store.setSealed(e.getKey(), (String) e.getValue());
            if (!store.sealed(e.getKey()).isEmpty()) old.edit().remove(e.getKey()).commit();
        }
    }

    /** make is only true when something new is saved. Reading never makes a new key. */
    private static synchronized SecretKey key(boolean make) throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if (keys.containsAlias(ALIAS)) return (SecretKey) keys.getKey(ALIAS, null);
        if (!make) return null;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
        return g.generateKey();
    }

    /** Returns false when Android could not store it. An empty value removes it. */
    boolean put(String name, String value) {
        if (value == null || value.isEmpty()) { store.setSealed(name, ""); return true; }
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key(true));
            c.updateAAD(name.getBytes(StandardCharsets.UTF_8));
            byte[] sealed = c.doFinal(value.getBytes(StandardCharsets.UTF_8));
            store.setSealed(name, Base64.encodeToString(c.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(sealed, Base64.NO_WRAP));
            return value.equals(get(name));
        } catch (Exception e) {
            store.addProblem("keystore", Store.where(e));
            return false;
        }
    }

    /** Null when something is saved but this phone cannot open it. It is kept, and never quietly thrown away. */
    private String open(String name) {
        String s = store.sealed(name);
        int colon = s.indexOf(':');
        if (colon < 0) return "";
        for (int attempt = 0; ; attempt++) {
            try {
                SecretKey k = key(false);
                if (k == null) return null;
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(128, Base64.decode(s.substring(0, colon), Base64.NO_WRAP)));
                c.updateAAD(name.getBytes(StandardCharsets.UTF_8));
                return new String(c.doFinal(Base64.decode(s.substring(colon + 1), Base64.NO_WRAP)), StandardCharsets.UTF_8);
            } catch (Exception e) {
                // The Keystore is another process, and now and then it is busy or just starting.
                if (attempt < 2) { SystemClock.sleep(80); continue; }
                return null;
            }
        }
    }

    String get(String name) { String s = open(name); return s == null ? "" : s; }
    boolean has(String name) { return !get(name).isEmpty(); }

    /** Saved, but Android's Keystore cannot open it any more, for example after the phone's data was moved. */
    boolean broken(String name) { return !store.sealed(name).isEmpty() && open(name) == null; }

    List<String> broken() {
        List<String> out = new ArrayList<>();
        for (String n : store.sealedNames()) if (broken(n)) out.add(n);
        return out;
    }
}
