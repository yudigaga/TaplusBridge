package io.github.yudigaga.taplusbridge.selection;

import android.os.Bundle;
import io.github.yudigaga.taplusbridge.config.QueryCleanup;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Set;

/** The source matches rule pairs locally without sending the selection or receiving a plaintext rule list. */
public final class SelectionCleanup {
    static final String KEY = "browser_cleanup";
    private static final int DIGEST_BYTES = 32;
    private final Set<ByteBuffer> custom = new HashSet<>();

    // Empty parameter names are reserved for domain exceptions, which never include a name.
    public static void writeTo(Bundle result, QueryCleanup cleanup) {
        if (!cleanup.enabled()) return;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MessageDigest digest = sha256();
        cleanup.forEachCustomRule((host, name) -> out.write(pair(digest, host, name), 0, DIGEST_BYTES));
        cleanup.forEachException(host -> out.write(pair(digest, host, ""), 0, DIGEST_BYTES));
        result.putByteArray(KEY, out.toByteArray());
    }

    SelectionCleanup(Object raw) {
        // At most 8192 names can fit in the 16384-character editor, including separators.
        if (!(raw instanceof byte[] data) || data.length > 8192 * DIGEST_BYTES || data.length % DIGEST_BYTES != 0)
            throw new IllegalArgumentException("Invalid cleanup rules");
        for (int offset = 0; offset < data.length; offset += DIGEST_BYTES)
            custom.add(ByteBuffer.wrap(data, offset, DIGEST_BYTES));
    }

    String clean(String url) {
        QueryCleanup defaults = QueryCleanup.defaults();
        if (custom.isEmpty()) return defaults.clean(url);
        MessageDigest digest = sha256();
        return defaults.clean(url, (host, name) -> !name.isEmpty() && custom.contains(ByteBuffer.wrap(pair(digest, host, name))),
                host -> custom.contains(ByteBuffer.wrap(pair(digest, host, ""))));
    }

    private static byte[] pair(MessageDigest digest, String host, String name) {
        return digest.digest((host + '\0' + name).getBytes(StandardCharsets.UTF_8));
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
