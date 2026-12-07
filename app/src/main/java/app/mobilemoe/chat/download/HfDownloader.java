package app.mobilemoe.chat.download;

import app.mobilemoe.chat.util.Sha;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Downloads repository files with resume, retries, free-space check and SHA-256 verification.
 * Each file is written to NAME.part and renamed when complete; a partial file is continued on the
 * next call (also after the app was killed). Blocking; call it from a background thread.
 */
public final class HfDownloader {
    public interface Listener {
        void onPlan(int fileCount, long totalBytes);

        void onFileStart(int index, int count, String path, long size);

        void onProgress(long doneBytes, long totalBytes, long bytesPerSecond);

        void onFileDone(int index, int count, String path);
    }

    public enum Status { OK, CANCELLED, AUTH, NOT_FOUND, NO_SPACE, NETWORK, CHECKSUM, ERROR }

    public static final class Result {
        public final Status status;
        public final String message;
        public final int httpStatus;

        Result(Status status, String message) {
            this(status, message, 0);
        }

        Result(Status status, String message, int httpStatus) {
            this.status = status;
            this.message = message;
            this.httpStatus = httpStatus;
        }
    }

    private static final long SPACE_MARGIN = 256L * 1024 * 1024;
    private static final int MAX_ATTEMPTS = 6;
    private static final int BUF = 256 * 1024;
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes\\s+(\\d+)-");

    private static final Listener NOOP = new Listener() {
        @Override public void onPlan(int fileCount, long totalBytes) { }
        @Override public void onFileStart(int index, int count, String path, long size) { }
        @Override public void onProgress(long doneBytes, long totalBytes, long bytesPerSecond) { }
        @Override public void onFileDone(int index, int count, String path) { }
    };

    private final HfClient client;

    public HfDownloader(HfClient client) { this.client = client; }

    /**
     * @param stripPrefix a leading folder removed from every path ("" keeps the paths as they are)
     * @param verify compare the SHA-256 with the repository's value when it is known
     * @param cancel set to true from another thread to stop (partial files are kept for the next try)
     */
    public Result download(String repoId, String revision, List<HfClient.RepoFile> files, String stripPrefix,
                           File destDir, boolean verify, Listener listener, AtomicBoolean cancel) {
        Listener lis = listener == null ? NOOP : listener;
        AtomicBoolean cx = cancel == null ? new AtomicBoolean(false) : cancel;
        if (files == null || files.isEmpty()) return new Result(Status.ERROR, "nothing to download");
        if (!destDir.isDirectory() && !destDir.mkdirs()) return new Result(Status.ERROR, "cannot create folder " + destDir);

        long total = 0;
        long need = 0;
        List<File> targets = new ArrayList<>();
        Set<File> seenTargets = new HashSet<>();
        for (HfClient.RepoFile f : files) {
            File t = targetOf(destDir, f.path, stripPrefix);
            if (t == null) return new Result(Status.ERROR, "unsafe file path: " + f.path);
            if (!seenTargets.add(t)) return new Result(Status.ERROR, "duplicate target filename");
            targets.add(t);
            long size = Math.max(0, f.size);
            total += size;
            long have = t.isFile() && t.length() == f.size ? f.size : new File(t.getPath() + ".part").length();
            need += Math.max(0, size - Math.min(have, size));
        }
        long usable = destDir.getUsableSpace();
        if (usable < need + SPACE_MARGIN) {
            return new Result(Status.NO_SPACE, "need " + mb(need + SPACE_MARGIN) + ", free " + mb(usable));
        }
        lis.onPlan(files.size(), total);
        Progress prog = new Progress(total, lis);
        for (int i = 0; i < files.size(); i++) {
            if (cx.get()) return new Result(Status.CANCELLED, "cancelled");
            HfClient.RepoFile f = files.get(i);
            File target = targets.get(i);
            lis.onFileStart(i + 1, files.size(), f.path, f.size);
            if (target.isFile() && f.size >= 0 && target.length() == f.size &&
                    fileMatches(target, f, verify)) {
                prog.add(f.size);
            } else {
                Result r = downloadOne(repoId, revision, f, target, verify, prog, cx);
                if (r.status != Status.OK) {
                    prog.flush();
                    return r;
                }
            }
            prog.flush();
            lis.onFileDone(i + 1, files.size(), f.path);
        }
        return cx.get() ? new Result(Status.CANCELLED, "cancelled") : new Result(Status.OK, "ok");
    }

    private Result downloadOne(String repoId, String revision, HfClient.RepoFile f, File target, boolean verify,
                               Progress prog, AtomicBoolean cx) {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return new Result(Status.ERROR, "cannot create folder " + parent);
        File part = new File(target.getPath() + ".part");
        String url = client.resolveUrl(repoId, revision, f.path);
        boolean wantHash = verify && (!f.sha256.isEmpty() || !f.gitBlobId.isEmpty());
        int attempt = 0;
        long counted = 0;
        while (true) {
            if (cx.get()) return new Result(Status.CANCELLED, "cancelled");
            long have = part.isFile() ? part.length() : 0;
            if (f.size > 0 && have > f.size) {
                part.delete();
                have = 0;
            }
            if (have != counted) {
                prog.add(have - counted);
                counted = have;
            }
            if (f.size > 0 && have == f.size) return finish(part, target, f, wantHash, null);
            HttpURLConnection c = null;
            try {
                c = Http.open(url, client.token(), have, client.userAgent(), client.allowHttp(), 20000, 30000);
                int code = c.getResponseCode();
                if (code == 401 || code == 403) return new Result(Status.AUTH, "HTTP " + code + ": login or license needed for " + f.path, code);
                if (code == 404) return new Result(Status.NOT_FOUND, "file not found: " + f.path);
                if (code == 416) {
                    if (have > 0) {
                        part.delete();
                        attempt++;
                        if (attempt >= MAX_ATTEMPTS) return new Result(Status.NETWORK, "the server refused to resume " + f.path);
                        continue;
                    }
                    throw new IOException("HTTP 416");
                }
                if (code == 429 || code >= 500) throw new IOException("HTTP " + code);
                if (code != 200 && code != 206) return new Result(Status.ERROR, "HTTP " + code + " for " + f.path);

                boolean append = code == 206 && have > 0;
                if (code == 206) {
                    if (contentRangeStart(c.getHeaderField("Content-Range")) != have) {
                        part.delete();
                        attempt++;
                        if (attempt >= MAX_ATTEMPTS) return new Result(Status.NETWORK, "the server resumed at the wrong offset for " + f.path);
                        continue;
                    }
                } else if (code == 200 && have > 0) {
                    part.delete();
                    prog.add(-counted);
                    counted = 0;
                }
                MessageDigest md = null;
                if (wantHash) {
                    md = digestFor(f);
                    if (append) Sha.update(md, part);
                }
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part, append)) {
                    byte[] buf = new byte[BUF];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (cx.get()) return new Result(Status.CANCELLED, "cancelled");
                        if (f.size >= 0 && counted + n > f.size) {
                            throw new IOException("Download exceeded expected length");
                        }
                        out.write(buf, 0, n);
                        if (md != null) md.update(buf, 0, n);
                        prog.add(n);
                        counted += n;
                    }
                }
                long len = part.length();
                if (f.size >= 0 && len != f.size) throw new IOException("connection ended early (" + len + " of " + f.size + " bytes)");
                return finish(part, target, f, wantHash, md);
            } catch (NoSuchAlgorithmException e) {
                return new Result(Status.ERROR, "SHA-256 is not available");
            } catch (IOException e) {
                if (cx.get()) return new Result(Status.CANCELLED, "cancelled");
                long now = part.isFile() ? part.length() : 0;
                if (now > have) attempt = 0;
                attempt++;
                if (attempt >= MAX_ATTEMPTS) return new Result(Status.NETWORK, "Network interrupted or server response did not match the requested file");
                if (!sleep(Math.min(30000L, 1000L << (attempt - 1)), cx)) return new Result(Status.CANCELLED, "cancelled");
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    private static Result finish(File part, File target, HfClient.RepoFile f, boolean wantHash, MessageDigest md) {
        try {
            if (f.size >= 0 && part.length() != f.size) {
                part.delete();
                return new Result(Status.ERROR, "size mismatch for " + f.path);
            }
            if (wantHash) {
                MessageDigest d = md;
                if (d == null) {
                    d = digestFor(f);
                    Sha.update(d, part);
                }
                String got = Sha.hex(d.digest());
                if (!got.equalsIgnoreCase(expectedHash(f))) {
                    part.delete();
                    return new Result(Status.CHECKSUM, "checksum mismatch for " + f.path + " (the download was damaged, try again)");
                }
            }
        } catch (NoSuchAlgorithmException | IOException e) {
            return new Result(Status.ERROR, "Could not verify the downloaded file");
        }
        if (target.exists()) target.delete();
        if (!part.renameTo(target)) return new Result(Status.ERROR, "cannot move the finished file into place: " + target);
        return new Result(Status.OK, "ok");
    }

    private static String expectedHash(HfClient.RepoFile file) {
        return file.sha256.isEmpty() ? file.gitBlobId : file.sha256;
    }

    private static MessageDigest digestFor(HfClient.RepoFile file) throws NoSuchAlgorithmException {
        if (!file.sha256.isEmpty()) return MessageDigest.getInstance("SHA-256");
        MessageDigest digest = MessageDigest.getInstance("SHA-1");
        digest.update(("blob " + file.size + "\0").getBytes(StandardCharsets.US_ASCII));
        return digest;
    }

    private static boolean fileMatches(File path, HfClient.RepoFile file, boolean verify) {
        if (!verify || expectedHash(file).isEmpty()) return true;
        try {
            MessageDigest digest = digestFor(file);
            Sha.update(digest, path);
            return expectedHash(file).equalsIgnoreCase(Sha.hex(digest.digest()));
        } catch (IOException | NoSuchAlgorithmException e) {
            return false;
        }
    }

    private static long contentRangeStart(String header) {
        if (header == null) return -1;
        Matcher m = CONTENT_RANGE.matcher(header);
        if (!m.find()) return -1;
        try {
            return Long.parseLong(m.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** destDir plus the repository path without stripPrefix; null if the path would leave destDir. */
    static File targetOf(File destDir, String path, String stripPrefix) {
        String p = path.replace('\\', '/');
        while (p.startsWith("/")) p = p.substring(1);
        String strip = stripPrefix == null ? "" : stripPrefix.replace('\\', '/');
        while (strip.startsWith("/")) strip = strip.substring(1);
        while (strip.endsWith("/")) strip = strip.substring(0, strip.length() - 1);
        if (!strip.isEmpty() && p.startsWith(strip + "/")) p = p.substring(strip.length() + 1);
        if (p.isEmpty()) return null;
        for (String seg : p.split("/", -1)) {
            if (seg.isEmpty() || seg.equals(".") || seg.equals("..")) return null;
        }
        File t = new File(destDir, p);
        try {
            String base = destDir.getCanonicalPath();
            String full = t.getCanonicalPath();
            if (!full.startsWith(base + File.separator)) return null;
        } catch (IOException e) {
            return null;
        }
        return t;
    }

    private static boolean sleep(long ms, AtomicBoolean cx) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (cx.get()) return false;
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !cx.get();
    }

    private static String mb(long b) {
        if (b >= 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f GB", b / (1024.0 * 1024 * 1024));
        return String.format(Locale.US, "%.0f MB", b / (1024.0 * 1024));
    }

    private static final class Progress {
        private final long total;
        private final Listener listener;
        private long done;
        private long lastMs;
        private long lastBytes;
        private double speed;

        Progress(long total, Listener listener) {
            this.total = total;
            this.listener = listener;
        }

        void add(long delta) {
            done = Math.max(0, done + delta);
            long now = System.currentTimeMillis();
            if (lastMs == 0) {
                lastMs = now;
                lastBytes = done;
                return;
            }
            if (now - lastMs >= 250) {
                double inst = (done - lastBytes) * 1000.0 / Math.max(1, now - lastMs);
                speed = speed == 0 ? inst : 0.7 * speed + 0.3 * inst;
                lastMs = now;
                lastBytes = done;
                listener.onProgress(done, total, (long) Math.max(0, speed));
            }
        }

        void flush() { listener.onProgress(done, total, (long) Math.max(0, speed)); }
    }
}
