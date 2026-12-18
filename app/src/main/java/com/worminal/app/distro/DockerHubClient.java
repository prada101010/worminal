package com.worminal.app.distro;

import com.worminal.app.net.Http;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Docker Hub public API: image search and tag listing. */
public final class DockerHubClient {

    public static final class SearchResult {
        public final String repoName;      // as shown, e.g. "debian" or "user/image"
        public final String apiRepo;       // with library/ prefix for official images
        public final String description;
        public final boolean official;
        public final long pulls;
        public final long stars;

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
            return list;
        } catch (Exception e) {
            throw new IOException("Invalid search response: " + e.getMessage());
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
