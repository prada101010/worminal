package com.worminal.app.distro;

import com.worminal.app.net.Http;
import com.worminal.app.net.ParallelDownloader;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class DockerClientTest {
    private static final Deque<Reply> replies = new ArrayDeque<>();
    private static final List<HttpURLConnection> requests = new ArrayList<>();
    private static final String MANIFEST = "{\"layers\":[{\"digest\":\"sha256:"
        + "a".repeat(64) + "\",\"size\":64}]}";

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @BeforeClass
    public static void installTransport() {
        URL.setURLStreamHandlerFactory(protocol -> "https".equals(protocol) ? new URLStreamHandler() {
            @Override
            protected java.net.URLConnection openConnection(URL url) throws IOException {
                Reply reply = replies.pollFirst();
                if (reply == null) throw new IOException("Unexpected request: " + url.getHost() + url.getPath());
                HttpURLConnection conn = new HttpURLConnection(url) {
                    @Override public int getResponseCode() { return reply.code; }
                    @Override public String getHeaderField(String key) { return reply.headers.get(key); }
                    @Override public InputStream getInputStream() {
                        return new ByteArrayInputStream(reply.body.getBytes(StandardCharsets.UTF_8));
                    }
                    @Override public InputStream getErrorStream() { return getInputStream(); }
                    @Override public void connect() {}
                    @Override public void disconnect() {}
                    @Override public boolean usingProxy() { return false; }
                };
                requests.add(conn);
                return conn;
            }
        } : null);
    }

    @Before
    public void reset() {
        replies.clear();
        requests.clear();
    }

    @After
    public void consumedReplies() {
        assertTrue("Unused replies", replies.isEmpty());
    }

    @Test
    public void tokenHasOneRepositoryScope() throws Exception {
        replies.add(new Reply(200, "{\"token\":\"token-value\"}"));
        assertEquals("token-value", DockerRegistryClient.getToken("library/debian"));
        URL url = requests.get(0).getURL();
        assertEquals("auth.docker.io", url.getHost());
        assertEquals("service=registry.docker.io&scope=repository:library/debian:pull",
            URLDecoder.decode(url.getQuery(), "UTF-8"));
    }

    @Test
    public void pullsWolfiFromChainguardRegistry() throws Exception {
        DockerRef ref = DockerRef.parse("https://cgr.dev/chainguard/wolfi-base:latest");
        assertEquals("cgr.dev/chainguard/wolfi-base", ref.apiRepo);
        replies.add(new Reply(200, "{\"token\":\"wolfi-token\"}"));
        replies.add(new Reply(200, MANIFEST));
        String token = DockerRegistryClient.getToken(ref.apiRepo);
        DockerRegistryClient.resolve(ref.apiRepo, ref.tag, token, "arm64-v8a");
        assertEquals("cgr.dev", requests.get(0).getURL().getHost());
        assertEquals("service=cgr.dev&scope=repository:chainguard/wolfi-base:pull",
            URLDecoder.decode(requests.get(0).getURL().getQuery(), "UTF-8"));
        assertEquals("https://cgr.dev/v2/chainguard/wolfi-base/manifests/latest",
            requests.get(1).getURL().toString());
        assertEquals("https://cgr.dev/v2/chainguard/wolfi-base/blobs/sha256:abc",
            DockerRegistryClient.blobUrl(ref.apiRepo, "sha256:abc"));
    }

    @Test
    public void acceptsAccessTokenForCommunityRepository() throws Exception {
        replies.add(new Reply(200, "{\"access_token\":\"community-token\"}"));
        assertEquals("community-token", DockerRegistryClient.getToken("kalilinux/kali-rolling"));
        assertTrue(URLDecoder.decode(requests.get(0).getURL().getQuery(), "UTF-8")
            .endsWith("scope=repository:kalilinux/kali-rolling:pull"));
    }

    @Test
    public void refreshesExpiredManifestToken() throws Exception {
        replies.add(new Reply(401, "expired"));
        replies.add(new Reply(200, "{\"token\":\"fresh\"}"));
        replies.add(new Reply(200, MANIFEST));
        DockerRegistryClient.ResolvedImage image = DockerRegistryClient.resolve(
            "library/debian", "stable-slim", "expired", "arm64-v8a");
        assertEquals(64, image.totalSize);
        assertEquals(1, image.layers.size());
        assertEquals("Bearer expired", requests.get(0).getRequestProperty("Authorization"));
        assertEquals("Bearer fresh", requests.get(2).getRequestProperty("Authorization"));
    }

    @Test
    public void stopsAfterOneUnauthorizedRetry() {
        replies.add(new Reply(401, "denied"));
        replies.add(new Reply(200, "{\"token\":\"fresh\"}"));
        replies.add(new Reply(401, "still denied"));
        Http.StatusException error = assertThrows(Http.StatusException.class, () ->
            DockerRegistryClient.resolve("private/image", "latest", "old", "arm64-v8a"));
        assertEquals(401, error.statusCode);
        assertEquals(3, requests.size());
    }

    @Test
    public void doesNotRefreshOnRateLimit() {
        replies.add(new Reply(429, "rate limit"));
        Http.StatusException error = assertThrows(Http.StatusException.class, () ->
            DockerRegistryClient.resolve("library/debian", "latest", "token", "arm64-v8a"));
        assertEquals(429, error.statusCode);
        assertEquals(1, requests.size());
    }

    @Test
    public void cdnRedirectDropsTokenAndKeepsRange() throws Exception {
        Reply redirect = new Reply(307, "");
        redirect.headers.put("Location", "https://cdn.example/layer?signature=secret");
        replies.add(redirect);
        replies.add(new Reply(206, "layer bytes"));
        HttpURLConnection conn = Http.open("https://registry-1.docker.io/v2/library/debian/blobs/digest",
            "GET", DockerRegistryClient.authHeaders("registry-token"), "bytes=0-10");
        conn.disconnect();
        assertEquals("Bearer registry-token", requests.get(0).getRequestProperty("Authorization"));
        assertNull(requests.get(1).getRequestProperty("Authorization"));
        assertEquals("bytes=0-10", requests.get(1).getRequestProperty("Range"));
    }

    @Test
    public void layerFailurePreservesStatusWithoutSignedQuery() throws Exception {
        replies.add(new Reply(401, "denied"));
        Http.StatusException error = assertThrows(Http.StatusException.class, () ->
            ParallelDownloader.download("https://cdn.example/layer?signature=secret", null,
                temporary.newFile(), 128, 1, null, () -> false));
        assertEquals(401, error.statusCode);
        assertTrue(error.getMessage().contains("cdn.example/layer"));
        assertFalse(error.getMessage().contains("secret"));
    }

    @Test
    public void logosStayAssociatedWithExactRepository() throws Exception {
        Map<String, String> icons = DockerHubClient.parseCatalogIcons("{\"results\":["
            + "{\"id\":\"someone/debian\",\"type\":\"image\",\"logo_url\":{\"small\":\"https://cdn.example/community.png\"}},"
            + "{\"id\":\"library/debian\",\"type\":\"image\",\"logo_url\":{\"large\":\"https://cdn.example/debian.png\"}},"
            + "{\"id\":\"owner/no-logo\",\"type\":\"image\"},"
            + "{\"id\":\"owner/http-logo\",\"type\":\"image\",\"logo_url\":{\"small\":\"http://cdn.example/logo.png\"}}]}");
        assertEquals("https://cdn.example/debian.png", icons.get("library/debian"));
        assertEquals("https://cdn.example/community.png", icons.get("someone/debian"));
        assertEquals("", icons.get("owner/no-logo"));
        assertEquals("", icons.get("owner/http-logo"));
        assertNull(icons.get("library/ubuntu"));
    }

    @Test
    public void iconFailureDoesNotBreakSearch() throws Exception {
        replies.add(new Reply(200, "{\"results\":[{\"repo_name\":\"debian\",\"is_official\":true}]}"));
        replies.add(new Reply(503, "unavailable"));
        List<DockerHubClient.SearchResult> results = new DockerHubClient().search("debian");
        assertEquals(1, results.size());
        assertEquals("library/debian", results.get(0).apiRepo);
        assertNull(results.get(0).iconUrl);
    }

    @Test
    public void rejectsMalformedCatalog() {
        assertThrows(IOException.class, () -> DockerHubClient.parseCatalogIcons("{}"));
        assertThrows(IOException.class, () -> DockerHubClient.parseCatalogIcons("not json"));
    }

    private static final class Reply {
        final int code;
        final String body;
        final Map<String, String> headers = new LinkedHashMap<>();

        Reply(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }
}
