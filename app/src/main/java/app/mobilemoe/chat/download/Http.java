package app.mobilemoe.chat.download;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;

/** Follows HTTPS redirects explicitly. Only the official HTTPS origin can receive a production token. */
@SuppressWarnings("deprecation")
final class Http {
    private Http() {}

    private static final int MAX_REDIRECTS = 8;

    static HttpURLConnection open(String url, String token, long rangeStart, String userAgent, boolean allowHttp,
                                  int connectMs, int readMs) throws IOException {
        return open(url, token, rangeStart, userAgent, allowHttp, connectMs, readMs, true);
    }

    static HttpURLConnection open(String url, String token, long rangeStart, String userAgent, boolean allowHttp,
                                  int connectMs, int readMs, boolean crossOrigin) throws IOException {
        URL origin = address(null, url);
        URL current = origin;
        boolean maySendToken = allowHttp || official(origin);
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            if (!current.getProtocol().equalsIgnoreCase("https")
                    && (!allowHttp || origin.getProtocol().equalsIgnoreCase("https"))) {
                throw new IOException("Refusing a non-HTTPS address");
            }
            HttpURLConnection connection = (HttpURLConnection) current.openConnection();
            boolean handoff = false;
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(connectMs);
                connection.setReadTimeout(readMs);
                connection.setRequestProperty("User-Agent", userAgent);
                connection.setRequestProperty("Accept-Encoding", "identity");
                if (maySendToken && token != null && !token.isEmpty()) {
                    connection.setRequestProperty("Authorization", "Bearer " + token);
                }
                if (rangeStart > 0) connection.setRequestProperty("Range", "bytes=" + rangeStart + "-");
                int code = connection.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.isEmpty()) throw new IOException("Missing redirect location");
                    current = address(current, location);
                    if (!sameOrigin(origin, current)) {
                        if (!crossOrigin) throw new IOException("Metadata redirect left the repository origin");
                        maySendToken = false;
                    }
                } else {
                    handoff = true;
                    return connection;
                }
            } finally {
                if (!handoff) connection.disconnect();
            }
        }
        throw new IOException("Too many redirects");
    }

    static URL address(URL base, String value) throws IOException {
        try {
            URL url = new URL(base, value);
            if ((!url.getProtocol().equalsIgnoreCase("https") && !url.getProtocol().equalsIgnoreCase("http"))
                    || url.getUserInfo() != null || url.getHost().isEmpty()) {
                throw new IOException("Invalid server address");
            }
            return url;
        } catch (java.net.MalformedURLException e) {
            // Do not propagate URLs or exception text containing temporary signed query strings.
            throw new IOException("Invalid server address");
        }
    }

    static boolean sameOrigin(URL a, URL b) {
        return a.getProtocol().equalsIgnoreCase(b.getProtocol())
                && a.getHost().equalsIgnoreCase(b.getHost()) && port(a) == port(b);
    }

    private static int port(URL url) {
        return url.getPort() < 0 ? url.getDefaultPort() : url.getPort();
    }

    private static boolean official(URL url) {
        return url.getProtocol().equalsIgnoreCase("https")
                && url.getHost().equalsIgnoreCase("huggingface.co") && port(url) == 443;
    }
}
