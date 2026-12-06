package dev.entrance.android;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class SavedServerStore {
    private static final Object LOCK = new Object();
    private static final String PROVIDER = "AndroidKeyStore";
    private static final String KEY_ALIAS = "entrance.saved-servers.v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final byte VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final AtomicFile file;

    SavedServerStore(Context context) {
        file = new AtomicFile(new File(context.getNoBackupFilesDir(), "saved-servers.enc"));
    }

    List<Connection> load() throws IOException, JSONException {
        synchronized (LOCK) {
            return read();
        }
    }

    List<Connection> save(JSONObject profile) throws IOException, JSONException {
        synchronized (LOCK) {
            List<Connection> servers = read();
            Connection server = Connection.fromSavedProfile(profile);
            servers.removeIf(server::sameServer);
            servers.add(0, server);
            write(servers);
            return servers;
        }
    }

    private List<Connection> read() throws IOException, JSONException {
        List<Connection> servers = new ArrayList<>();
        byte[] encoded;
        try {
            encoded = file.readFully();
        } catch (FileNotFoundException error) {
            if (file.getBaseFile().exists()) throw error;
            return servers;
        }
        if (encoded.length < 1 + NONCE_BYTES + TAG_BITS / 8 || encoded[0] != VERSION) {
            throw new IOException("Invalid saved server file");
        }

        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key(false),
                    new GCMParameterSpec(TAG_BITS, encoded, 1, NONCE_BYTES));
            cipher.updateAAD(new byte[] {VERSION});
            int offset = 1 + NONCE_BYTES;
            String json = new String(cipher.doFinal(encoded, offset, encoded.length - offset),
                    StandardCharsets.UTF_8);
            JSONArray profiles = new JSONArray(json);
            for (int index = 0; index < profiles.length(); index++) {
                servers.add(Connection.fromSavedProfile(profiles.getJSONObject(index)));
            }
            return servers;
        } catch (GeneralSecurityException error) {
            throw new IOException("Could not decrypt saved servers", error);
        }
    }

    private void write(List<Connection> servers) throws IOException, JSONException {
        JSONArray profiles = new JSONArray();
        for (Connection server : servers) profiles.put(server.savedProfile());
        byte[] encoded;
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            cipher.updateAAD(new byte[] {VERSION});
            byte[] nonce = cipher.getIV();
            if (nonce.length != NONCE_BYTES) throw new IOException("Invalid AES-GCM nonce");
            byte[] ciphertext = cipher.doFinal(profiles.toString().getBytes(StandardCharsets.UTF_8));
            encoded = ByteBuffer.allocate(1 + NONCE_BYTES + ciphertext.length)
                    .put(VERSION).put(nonce).put(ciphertext).array();
        } catch (GeneralSecurityException error) {
            throw new IOException("Could not encrypt saved servers", error);
        }

        FileOutputStream output = file.startWrite();
        try {
            output.write(encoded);
            output.getFD().sync();
            file.finishWrite(output);
        } catch (IOException | RuntimeException error) {
            file.failWrite(output);
            throw error;
        }
        if (!Arrays.equals(file.readFully(), encoded)) {
            throw new IOException("Could not commit the saved server file");
        }
    }

    private static SecretKey key(boolean create) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(PROVIDER);
        store.load(null);
        Key existing = store.getKey(KEY_ALIAS, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        if (!create) throw new GeneralSecurityException("Saved server key is unavailable");

        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }
}
