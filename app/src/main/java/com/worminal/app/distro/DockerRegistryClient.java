package com.worminal.app.distro;

import com.worminal.app.net.Http;
import com.worminal.app.util.WorminalDirs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class DockerRegistryClient {

    public static final class Layer {
        public final String digest;
        public final long size;
        public final String mediaType;

        public Layer(String digest, long size, String mediaType) {
            this.digest = digest;
            this.size = size;
            this.mediaType = mediaType;
        }
    }

    public static final class ResolvedImage {
        public final List<Layer> layers;
        public final long totalSize;

        public ResolvedImage(List<Layer> layers, long totalSize) {
            this.layers = layers;
            this.totalSize = totalSize;
        }
    }

    private static final String AUTH_URL = "https://auth.docker.io/token?service=registry.docker.io&scope=";
    private static final String REGISTRY = "https://registry-1.docker.io/v2/";

    private static final String ACCEPT_INDEX =
        "application/vnd.oci.image.index.v1+json, " +
        "application/vnd.docker.distribution.manifest.list.v2+json, " +
        "application/vnd.oci.image.manifest.v1+json, " +
        "application/vnd.docker.distribution.manifest.v2+json";

    private static final String ACCEPT_MANIFEST =
        "application/vnd.oci.image.manifest.v1+json, " +
        "application/vnd.docker.distribution.manifest.v2+json";

    private DockerRegistryClient() {}

    public static String getToken(String apiRepo) throws IOException {
        String scope = URLEncoder.encode("repository:" + repository(apiRepo) + ":pull", "UTF-8");
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        String authUrl = apiRepo.startsWith("cgr.dev/")
            ? "https://cgr.dev/token?service=cgr.dev&scope=" : AUTH_URL;
        String body = Http.getString(authUrl + scope, headers);
        try {
            JSONObject json = new JSONObject(body);
            String token = json.optString("token", "");
            if (token.isEmpty()) token = json.optString("access_token", "");
            if (token.isEmpty()) throw new IOException("Docker Hub did not return an auth token");
            return token;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Invalid auth response from Docker Hub: " + e.getMessage());
        }
    }

    private static JSONObject fetchManifestJson(String apiRepo, String reference, String token, String accept) throws IOException {
        String url = registry(apiRepo) + repository(apiRepo) + "/manifests/" + reference;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + token);
        headers.put("Accept", accept);
        String body;
        try {
            body = Http.getString(url, headers);
        } catch (Http.StatusException e) {
            if (e.statusCode != 401) throw e;
            headers.put("Authorization", "Bearer " + getToken(apiRepo));
            body = Http.getString(url, headers);
        }
        try {
            return new JSONObject(body);
        } catch (Exception e) {
            throw new IOException("Invalid manifest JSON: " + e.getMessage());
        }
    }

    public static ResolvedImage resolve(String apiRepo, String tag, String token, String abi) throws IOException {
        JSONObject manifest = fetchManifestJson(apiRepo, tag, token, ACCEPT_INDEX);

        if (manifest.has("manifests")) {
            JSONArray manifests = manifest.optJSONArray("manifests");
            String wantArch = WorminalDirs.ociArchitecture(abi);
            String wantVariant = WorminalDirs.ociVariant(abi);
            String chosenDigest = null;
            String chosenDesc = null;
            String fallbackDigest = null;
            if (manifests != null) {
                for (int i = 0; i < manifests.length(); i++) {
                    JSONObject m = manifests.optJSONObject(i);
                    if (m == null) continue;
                    JSONObject p = m.optJSONObject("platform");
                    if (p == null) continue;
                    String os = p.optString("os", "");
                    String arch = p.optString("architecture", "");
                    String variant = p.optString("variant", "");
                    if (!"linux".equals(os)) continue;
                    if (!wantArch.equals(arch)) continue;
                    String digest = m.optString("digest", "");
                    if (digest.isEmpty()) continue;
                    if (wantVariant != null && !wantVariant.isEmpty()) {
                        if (wantVariant.equals(variant)) {
                            chosenDigest = digest;
                            chosenDesc = arch + (variant.isEmpty() ? "" : "/" + variant);
                            break;
                        }
                        if (fallbackDigest == null) {
                            fallbackDigest = digest;
                            chosenDesc = arch;
                        }
                    } else {
                        chosenDigest = digest;
                        chosenDesc = arch + (variant.isEmpty() ? "" : "/" + variant);
                        break;
                    }
                }
            }
            if (chosenDigest == null) chosenDigest = fallbackDigest;
            if (chosenDigest == null) {
                throw new IOException("Image " + apiRepo + ":" + tag + " does not support this device architecture ("
                    + wantArch + (wantVariant == null ? "" : "/" + wantVariant) + ")");
            }
            manifest = fetchManifestJson(apiRepo, chosenDigest, token, ACCEPT_MANIFEST);
        }

        if (!manifest.has("layers")) {
            if (manifest.has("fsLayers")) {
                throw new IOException("Legacy Docker schema v1 images are not supported");
            }
            throw new IOException("Image manifest has no layers");
        }
        JSONArray layersJson = manifest.optJSONArray("layers");
        List<Layer> layers = new ArrayList<>();
        long total = 0;
        if (layersJson != null) {
            for (int i = 0; i < layersJson.length(); i++) {
                JSONObject l = layersJson.optJSONObject(i);
                if (l == null) continue;
                String digest = l.optString("digest", "");
                long size = l.optLong("size", 0);
                String mediaType = l.optString("mediaType", "");
                if (digest.isEmpty()) continue;
                if (!digest.startsWith("sha256:") || digest.length() != 71) {
                    throw new IOException("Unsupported layer digest: " + digest);
                }
                if (size < 0) size = 0;
                layers.add(new Layer(digest, size, mediaType));
                total += Math.max(0, size);
            }
        }
        if (layers.isEmpty()) throw new IOException("Image manifest contains no downloadable layers");
        return new ResolvedImage(layers, total);
    }

    public static String blobUrl(String apiRepo, String digest) {
        return registry(apiRepo) + repository(apiRepo) + "/blobs/" + digest;
    }

    private static String repository(String apiRepo) {
        return apiRepo.startsWith("cgr.dev/") ? apiRepo.substring("cgr.dev/".length()) : apiRepo;
    }

    private static String registry(String apiRepo) {
        return apiRepo.startsWith("cgr.dev/") ? "https://cgr.dev/v2/" : REGISTRY;
    }

    public static Map<String, String> authHeaders(String token) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + token);
        return headers;
    }
}
