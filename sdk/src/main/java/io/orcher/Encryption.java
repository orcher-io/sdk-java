package io.orcher;

import com.google.protobuf.ByteString;
import io.orcher.internal.proto.host.PayloadCompression;
import io.orcher.internal.proto.host.PayloadSeal;
import java.security.SecureRandom;
import java.util.Map;
import java.util.TreeMap;

/**
 * Encrypts every value with AES-256-GCM before it is sent to the engine, and decrypts it when it
 * comes back: the inputs and results of workflows, tasks and actors, events, queries, updates and
 * state. The engine never has the key. Names, ids, headers and error messages are not encrypted, so
 * keep secrets out of those.
 *
 * <pre>{@code
 * var encryption = Encryption.withKey(key).keyId("2026-12");
 * var client = Client.builder().encryption(encryption).build();
 * var worker = Worker.builder().encryption(encryption).taskQueue("orders").build();
 * }</pre>
 *
 * <p>A client and the workers it works with need the same key. What a worker can't decrypt doesn't
 * fail: it waits for a worker that can.
 *
 * <p>To change the key, give the new one another {@link #keyId} and add the old one with {@link
 * #decryptionKey}. Only values encrypted with a key id name their key, so set one from the start.
 *
 * <p>Values that are not encrypted are read as they are, so that encryption can be turned on while
 * workflows run. Once everything is encrypted, turn that off with {@link #rejectUnencrypted}.
 */
public final class Encryption {
    private static final int KEY_BYTES = 32;

    private final byte[] key;
    private final String keyId;
    private final Map<String, byte[]> decryptionKeys;
    private final boolean rejectUnencrypted;

    private Encryption(
            byte[] key,
            String keyId,
            Map<String, byte[]> decryptionKeys,
            boolean rejectUnencrypted) {
        this.key = key;
        this.keyId = keyId;
        this.decryptionKeys = decryptionKeys;
        this.rejectUnencrypted = rejectUnencrypted;
    }

    /** Makes a random key. Keep it where secrets are kept. */
    public static byte[] generateKey() {
        byte[] key = new byte[KEY_BYTES];
        new SecureRandom().nextBytes(key);
        return key;
    }

    /**
     * Encrypts with {@code key}.
     *
     * @param key 32 bytes, such as {@link #generateKey} makes
     */
    public static Encryption withKey(byte[] key) {
        return new Encryption(checked("the encryption key", key), "", new TreeMap<>(), false);
    }

    /** Names the key. The name is stored with each value, not encrypted. */
    public Encryption keyId(String id) {
        if (id.isBlank()) {
            throw new IllegalArgumentException("the encryption key's id is blank");
        }
        checkOther(id, decryptionKeys);
        return new Encryption(key, id, decryptionKeys, rejectUnencrypted);
    }

    /** Adds a key that is no longer used to encrypt, to read what it encrypted. */
    public Encryption decryptionKey(String id, byte[] key) {
        if (id.isBlank()) {
            throw new IllegalArgumentException("a decryption key's id is blank");
        }
        var keys = new TreeMap<>(decryptionKeys);
        keys.put(id, checked("the decryption key \"" + id + "\"", key));
        checkOther(keyId, keys);
        return new Encryption(this.key, keyId, keys, rejectUnencrypted);
    }

    /**
     * Refuses every value received that is not encrypted, except an empty one, instead of reading
     * it as it is. Without this, whoever can write to the engine's storage can replace an encrypted
     * value with a plain one unnoticed.
     *
     * <p>Turn it on once every running workflow, and every client and worker, encrypts its values.
     * A refused value is treated as one that can't be decrypted.
     */
    public Encryption rejectUnencrypted() {
        return new Encryption(key, keyId, decryptionKeys, true);
    }

    private static void checkOther(String id, Map<String, byte[]> keys) {
        if (keys.containsKey(id)) {
            throw new IllegalArgumentException(
                    "a decryption key has the encryption key's id, \"" + id + "\"");
        }
    }

    private static byte[] checked(String what, byte[] key) {
        if (key.length != KEY_BYTES) {
            throw new IllegalArgumentException(
                    what + " must be " + KEY_BYTES + " bytes, got " + key.length);
        }
        return key.clone();
    }

    /** Describes it without its keys. */
    @Override
    public String toString() {
        return "Encryption(key hidden, id \""
                + keyId
                + "\", also decrypts "
                + decryptionKeys.keySet()
                + (rejectUnencrypted ? ", rejects unencrypted" : "")
                + ")";
    }

    /** Both as the core takes them. */
    static PayloadSeal seal(Encryption encryption, Compression compression) {
        var seal =
                PayloadSeal.newBuilder()
                        .setCompression(
                                PayloadCompression.valueOf(
                                        "PAYLOAD_COMPRESSION_" + compression.name()));
        if (encryption != null) {
            seal.setEncryptionKey(ByteString.copyFrom(encryption.key))
                    .setKeyId(encryption.keyId)
                    .setRejectUnencrypted(encryption.rejectUnencrypted);
            encryption.decryptionKeys.forEach(
                    (id, key) -> seal.putDecryptionKeys(id, ByteString.copyFrom(key)));
        }
        return seal.build();
    }
}
