package app.mobilemoe.chat.download;

import app.mobilemoe.chat.util.MiniJson;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Set;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Talks to a Hugging Face compatible server (huggingface.co or a mirror such as hf-mirror.com):
 * lists the files of a repository and builds download URLs. Blocking; call it from a background thread.
 */
public final class HfClient {
    public static final String DEFAULT_ENDPOINT = "https://huggingface.co";

    public static final class RepoFile {
        public final String path;
        public final long size;
        /** SHA-256 of the content (from the LFS metadata), "" if the server did not say. */
        public final String sha256;

        public final String gitBlobId;

        public RepoFile(String path, long size, String sha256) { this(path, size, sha256, ""); }

        public RepoFile(String path, long size, String sha256, String gitBlobId) {
            this.path = path;
            this.size = size;
            this.sha256 = sha256 == null ? "" : sha256;
            this.gitBlobId = gitBlobId == null ? "" : gitBlobId;
        }

        /** The file name without its folder. */
        public String name() {
            int i = path.lastIndexOf('/');
            return i < 0 ? path : path.substring(i + 1);
        }
    }

    public static final class ApiException extends IOException {
        private static final long serialVersionUID = 1L;
        public final int status;

        public ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private static final Pattern REPO_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}/[A-Za-z0-9][A-Za-z0-9._-]{0,95}$");
    private static final Pattern NEXT_LINK = Pattern.compile("<([^>]+)>\\s*;\\s*rel=\"next\"");

    private final String endpoint;
    private final String token;
    private final boolean allowHttp;
    private final String userAgent = "MobileMoEChat/1.0 (Android)";

    public HfClient(String endpoint, String token) { this(endpoint, token, false); }

    /** @param allowHttp only for tests against a local server */
    public HfClient(String endpoint, String token, boolean allowHttp) {
        String e = endpoint == null || endpoint.trim().isEmpty() ? DEFAULT_ENDPOINT : endpoint.trim();
        while (e.endsWith("/")) e = e.substring(0, e.length() - 1);
        this.endpoint = e;
        this.token = token == null ? "" : token.trim();
        this.allowHttp = allowHttp;
    }

    String token() { return token; }

    String userAgent() { return userAgent; }

    boolean allowHttp() { return allowHttp; }

    public String endpoint() { return endpoint; }

    public static boolean validRepoId(String id) { return id != null && REPO_ID.matcher(id).matches(); }

    /** All files of the repository (folders are searched recursively). */
    public List<RepoFile> listFiles(String repoId, String revision) throws IOException {
        if (!validRepoId(repoId)) throw new IOException("invalid repository id: " + repoId);
        String rev = revision == null || revision.isEmpty() ? "main" : revision;
        String url = endpoint + "/api/models/" + repoId + "/tree/" + enc(rev) + "?recursive=true";
        List<RepoFile> out = new ArrayList<>();
        URL first = Http.address(null, url);
        Set<String> seen = new HashSet<>();
        while (url != null) {
            if (!seen.add(url) || seen.size() > 50) throw new IOException("File listing did not finish");
            HttpURLConnection c = Http.open(url, token, 0, userAgent, allowHttp, 15000, 30000, false);
            try {
                check(c.getResponseCode());
                Object parsed = parse(readAll(c.getInputStream(), 16 << 20));
                if (!(parsed instanceof List)) throw new IOException("unexpected answer from the server");
                for (Object o : (List<?>) parsed) {
                    if (!(o instanceof Map)) continue;
                    Map<?, ?> m = (Map<?, ?>) o;
                    if (!"file".equals(m.get("type")) || !(m.get("path") instanceof String)) continue;
                    long size = m.get("size") instanceof Number ? ((Number) m.get("size")).longValue() : -1;
                    String sha = "";
                    Object lfs = m.get("lfs");
                    if (lfs instanceof Map) {
                        Object oid = ((Map<?, ?>) lfs).get("oid");
                        if (oid instanceof String && ((String) oid).matches("[a-fA-F0-9]{64}")) sha = (String) oid;
                        Object ls = ((Map<?, ?>) lfs).get("size");
                        if (ls instanceof Number) size = ((Number) ls).longValue();
                    }
                    Object oid = m.get("oid");
                    String blob = !(lfs instanceof Map) && oid instanceof String &&
                            ((String) oid).matches("[a-fA-F0-9]{40}") ? (String) oid : "";
                    out.add(new RepoFile((String) m.get("path"), size, sha, blob));
                }
                url = nextLink(first, c.getURL(), c.getHeaderField("Link"));
            } finally {
                c.disconnect();
            }
        }
        return out;
    }

    /** Repository ids matching a search, for example author "facebook" and query "MobileMoE". */
    public List<String> searchModels(String author, String query, int limit) throws IOException {
        String url = endpoint + "/api/models?limit=" + Math.max(1, Math.min(100, limit))
                + (author == null || author.isEmpty() ? "" : "&author=" + enc(author))
                + (query == null || query.isEmpty() ? "" : "&search=" + enc(query));
        HttpURLConnection c = Http.open(url, token, 0, userAgent, allowHttp, 15000, 30000, false);
        try {
            check(c.getResponseCode());
            Object parsed = parse(readAll(c.getInputStream(), 8 << 20));
            List<String> ids = new ArrayList<>();
            if (parsed instanceof List) {
                for (Object o : (List<?>) parsed) {
                    if (!(o instanceof Map)) continue;
                    Object id = ((Map<?, ?>) o).get("id");
                    if (!(id instanceof String)) id = ((Map<?, ?>) o).get("modelId");
                    if (id instanceof String && validRepoId((String) id)) ids.add((String) id);
                }
            }
            return ids;
        } finally {
            c.disconnect();
        }
    }

    String resolveUrl(String repoId, String revision, String path) {
        String rev = revision == null || revision.isEmpty() ? "main" : revision;
        return endpoint + "/" + repoId + "/resolve/" + enc(rev) + "/" + encPath(path);
    }

    private String nextLink(URL first, URL current, String header) throws IOException {
        if (header == null) return null;
        Matcher m = NEXT_LINK.matcher(header);
        if (!m.find()) return null;
        URL next = Http.address(current, m.group(1));
        if (!Http.sameOrigin(first, next) || !first.getPath().equals(next.getPath())) {
            throw new IOException("Invalid next page for repository tree");
        }
        return next.toExternalForm();
    }

    private static void check(int code) throws ApiException {
        if (code == 200) return;
        if (code == 401) throw new ApiException(401, "login required: use an access token (Hugging Face > Settings > Access Tokens)");
        if (code == 403) throw new ApiException(403, "access denied: accept the model license on its Hugging Face page and use a token with read access");
        if (code == 404) throw new ApiException(404, "repository or file not found");
        if (code == 429) throw new ApiException(429, "too many requests, try again in a minute");
        throw new ApiException(code, "server answered HTTP " + code);
    }

    private static Object parse(String body) throws IOException {
        try {
            return MiniJson.parse(body);
        } catch (IllegalArgumentException e) {
            throw new IOException("the server answer could not be read");
        }
    }

    private static String readAll(InputStream in, int cap) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) {
            bos.write(buf, 0, n);
            if (bos.size() > cap) throw new IOException("the server answer is too large");
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    static String encPath(String path) {
        StringBuilder b = new StringBuilder();
        for (String seg : path.split("/")) {
            if (seg.isEmpty()) continue;
            if (b.length() > 0) b.append('/');
            b.append(enc(seg));
        }
        return b.toString();
    }
}
