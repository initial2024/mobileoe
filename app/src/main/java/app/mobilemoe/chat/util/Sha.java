package app.mobilemoe.chat.util;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;

/** SHA-256 helpers. */
public final class Sha {
    private Sha() {}

    public static String hex(byte[] digest) {
        StringBuilder b = new StringBuilder(digest.length * 2);
        for (byte x : digest) b.append(Character.forDigit((x >> 4) & 0xf, 16)).append(Character.forDigit(x & 0xf, 16));
        return b.toString();
    }

    /** Feeds a whole file into the digest. */
    public static void update(MessageDigest md, File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[1 << 20];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
        }
    }
}
