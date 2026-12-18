package com.worminal.app.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

public final class Http {

    public static final String USER_AGENT = "Worminal/1.0 (Android)";
    public static final int DEFAULT_CONNECT_TIMEOUT = 20000;
    public static final int DEFAULT_READ_TIMEOUT = 45000;

    private Http() {}

    public static final class StatusException extends IOException {
        public final int statusCode;

        private StatusException(int statusCode, String endpoint, String detail) {
            super("HTTP " + statusCode + " from " + endpoint
                + (detail.isEmpty() ? "" : ": " + detail));
            this.statusCode = statusCode;
        }
    }

    public static StatusException statusError(HttpURLConnection conn) throws IOException {
        URL url = conn.getURL();
        /* Query strings may contain CDN credentials. */
        return new StatusException(conn.getResponseCode(), url.getHost() + url.getPath(),
            trimError(readError(conn)));
    }

    public static HttpURLConnection open(String url, String method, Map<String, String> headers, String range)
        throws IOException {
        return open(url, method, headers, range, DEFAULT_CONNECT_TIMEOUT, DEFAULT_READ_TIMEOUT);
    }

    /* Drop credentials across hosts, but retain Range for registry CDN redirects. */
    public static HttpURLConnection open(String url, String method, Map<String, String> headers, String range,
                                         int connectTimeoutMs, int readTimeoutMs) throws IOException {
        URL current = new URL(url);
        String auth = headers != null ? headers.get("Authorization") : null;
        String originalHost = current.getHost();

        for (int redirects = 0; redirects < 9; redirects++) {
            HttpURLConnection conn = (HttpURLConnection) current.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod(method);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept-Encoding", "identity");

            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    String key = e.getKey();
                    if (key == null || e.getValue() == null) continue;
                    if ("Authorization".equalsIgnoreCase(key)) continue;
                    if ("User-Agent".equalsIgnoreCase(key) || "Accept-Encoding".equalsIgnoreCase(key)) continue;
                    if ("Range".equalsIgnoreCase(key)) continue;
                    conn.setRequestProperty(key, e.getValue());
                }
            }
            if (auth != null && current.getHost().equals(originalHost)) {
                conn.setRequestProperty("Authorization", auth);
            }
            if (range != null && !range.isEmpty()) conn.setRequestProperty("Range", range);

            int code = conn.getResponseCode();
            if (isRedirect(code)) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.isEmpty()) {
                    throw new IOException("HTTP " + code + " redirect without Location");
                }
                URL next = new URL(current, location);
                if (!next.getHost().equals(current.getHost())) {
                    auth = null;
                    originalHost = next.getHost();
                }
                current = next;
                continue;
            }
            return conn;
        }
        throw new IOException("Too many HTTP redirects");
    }

    private static boolean isRedirect(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    public static String readError(HttpURLConnection conn) {
        try {
            InputStream err = conn.getErrorStream();
            if (err == null) return "";
            try (InputStream in = err) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[2048];
                int read;
                int total = 0;
                while ((read = in.read(buf)) != -1 && total < 4096) {
                    out.write(buf, 0, read);
                    total += read;
                }
                return new String(out.toByteArray(), "UTF-8").trim();
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String readBody(HttpURLConnection conn) throws IOException {
        int code = conn.getResponseCode();
        InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (stream == null) return "";
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int read;
            while ((read = in.read(buf)) != -1) out.write(buf, 0, read);
            return new String(out.toByteArray(), "UTF-8");
        }
    }

    public static String getString(String url, Map<String, String> headers) throws IOException {
        HttpURLConnection conn = open(url, "GET", headers, null);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw statusError(conn);
            }
            return readBody(conn);
        } finally {
            conn.disconnect();
        }
    }

    public static String trimError(String text) {
        if (text == null) return "";
        text = text.replace('\n', ' ').replace('\r', ' ').trim();
        if (text.length() > 220) text = text.substring(0, 220) + "…";
        return text;
    }
}
