package com.worminal.app.distro;

import com.worminal.app.net.Http;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class DockerHubClient {

    public static final class SearchResult {
        public final String repoName;
        public final String apiRepo;
        public final String description;
        public final boolean official;
        public final long pulls;
        public final long stars;
        public String iconUrl;

        public SearchResult(String repoName, String apiRepo, String description, boolean official, long pulls, long stars) {
            this.repoName = repoName;
            this.apiRepo = apiRepo;
            this.description = description;
            this.official = official;
            this.pulls = pulls;
            this.stars = stars;
        }
    }

    private Map<String, String> jsonHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        return headers;
    }

    public List<SearchResult> search(String query) throws IOException {
        if (query == null) query = "";
        String q = URLEncoder.encode(query.trim(), "UTF-8");
        String url = "https://hub.docker.com/v2/search/repositories/?query=" + q + "&page_size=25&page=1";
        String body = Http.getString(url, jsonHeaders());
        try {
            JSONObject root = new JSONObject(body);
            JSONArray results = root.optJSONArray("results");
            List<SearchResult> list = new ArrayList<>();
            if (results != null) {
                for (int i = 0; i < results.length(); i++) {
                    JSONObject item = results.optJSONObject(i);
                    if (item == null) continue;
                    String repoName = item.optString("repo_name", "").trim();
                    if (repoName.isEmpty()) continue;
                    boolean official = item.optBoolean("is_official", false);
                    String apiRepo = (official && !repoName.contains("/")) ? "library/" + repoName : repoName;
                    String desc = item.optString("short_description", "").trim();
                    long pulls = item.optLong("pull_count", 0);
                    long stars = item.optLong("star_count", 0);
                    list.add(new SearchResult(repoName, apiRepo, desc, official, pulls, stars));
                }
            }
            /* Catalog failure must not discard search results. */
            try {
                Map<String, String> icons = catalogIcons(query);
                for (SearchResult result : list) result.iconUrl = icons.get(result.apiRepo);
            } catch (IOException ignored) {
            }
            return list;
        } catch (Exception e) {
            throw new IOException("Invalid search response: " + e.getMessage());
        }
    }

    public String iconUrl(String apiRepo) throws IOException {
        if (apiRepo.startsWith("cgr.dev/")) return null;
        return catalogIcons(apiRepo).get(apiRepo);
    }

    private Map<String, String> catalogIcons(String query) throws IOException {
        String url = "https://hub.docker.com/api/search/v3/catalog/search?query="
            + URLEncoder.encode(query == null ? "" : query.trim(), "UTF-8") + "&size=25";
        HttpURLConnection conn = Http.open(url, "GET", jsonHeaders(), null, 8000, 8000);
        try {
            if (conn.getResponseCode() != 200) throw Http.statusError(conn);
            return parseCatalogIcons(Http.readBody(conn));
        } finally {
            conn.disconnect();
        }
    }

    static Map<String, String> parseCatalogIcons(String body) throws IOException {
        try {
            JSONArray results = new JSONObject(body).optJSONArray("results");
            if (results == null) throw new IOException("Docker Hub returned no image metadata");
            Map<String, String> icons = new LinkedHashMap<>();
            for (int i = 0; i < results.length(); i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null || !"image".equals(item.optString("type"))) continue;
                String repo = item.optString("id", "");
                if (repo.isEmpty()) continue;
                JSONObject logo = item.optJSONObject("logo_url");
                String icon = logo == null ? "" : logo.optString("small", "");
                if (icon.isEmpty() && logo != null) icon = logo.optString("large", "");
                /* Search results may contain similarly named repositories. */
                icons.put(repo, icon.startsWith("https://") ? icon : "");
            }
            return icons;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Could not read Docker Hub image metadata", e);
        }
    }

    public List<String> tags(String apiRepo) throws IOException {
        String url = "https://hub.docker.com/v2/repositories/" + apiRepo + "/tags?page_size=50&ordering=last_updated";
        String body = Http.getString(url, jsonHeaders());
        try {
            JSONObject root = new JSONObject(body);
            JSONArray results = root.optJSONArray("results");
            List<String> tags = new ArrayList<>();
            if (results != null) {
                for (int i = 0; i < results.length(); i++) {
                    JSONObject item = results.optJSONObject(i);
                    if (item == null) continue;
                    String name = item.optString("name", "");
                    if (!name.isEmpty() && !tags.contains(name)) tags.add(name);
                }
            }
            Collections.sort(tags, (a, b) -> {
                if ("latest".equals(a)) return -1;
                if ("latest".equals(b)) return 1;
                return 0;
            });
            return tags;
        } catch (Exception e) {
            throw new IOException("Invalid tags response: " + e.getMessage());
        }
    }
}
