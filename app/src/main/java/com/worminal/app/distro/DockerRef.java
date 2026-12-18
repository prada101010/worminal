package com.worminal.app.distro;

import java.net.URI;
import java.net.URLDecoder;
import java.util.Locale;
import java.util.regex.Pattern;

/** Parsed Docker Hub image reference or hub.docker.com link. */
public final class DockerRef {

    private static final Pattern REPO_PATTERN = Pattern.compile("^[a-z0-9]+(?:[._-][a-z0-9]+)*(?:/[a-z0-9]+(?:[._-][a-z0-9]+)*)*$");
    private static final Pattern TAG_PATTERN = Pattern.compile("^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$");

    /** Repository for Docker Hub / Registry API, with "library/" prefix for official images. */
    public final String apiRepo;
    /** Tag to pull. */
    public final String tag;
    /** Human-friendly repo name without the "library/" prefix. */
    public final String displayRepo;
    /** True if the input was a Hub page link without an explicit tag, so a tag picker is useful. */
    public final boolean hubPageWithoutTag;

    private DockerRef(String apiRepo, String tag, String displayRepo, boolean hubPageWithoutTag) {
        this.apiRepo = apiRepo;
        this.tag = tag;
        this.displayRepo = displayRepo;
        this.hubPageWithoutTag = hubPageWithoutTag;
    }

    public String displayRef() {
        return displayRepo + ":" + tag;
    }

    public String registryReference() {
        return apiRepo + ":" + tag;
    }

    public static DockerRef parse(String input) {
        if (input == null) throw new IllegalArgumentException("Empty input");
        String value = input.trim();
        if (value.isEmpty()) throw new IllegalArgumentException("Empty input");

        if (value.startsWith("http://") || value.startsWith("https://")) {
            return parseHubUrl(value);
        }

        // Strip docker.io prefixes commonly pasted from commands.
        String lower = value.toLowerCase(Locale.ROOT);
        for (String prefix : new String[]{"docker.io/", "index.docker.io/", "registry-1.docker.io/", "hub.docker.com/"}) {
            if (lower.startsWith(prefix)) {
                value = value.substring(prefix.length());
                lower = value.toLowerCase(Locale.ROOT);
            }
        }
        if (lower.startsWith("_/")) {
            value = value.substring(2);
        } else if (lower.startsWith("r/")) {
            value = value.substring(2);
        }
        value = value.replaceAll("^/+", "");
        if (value.isEmpty()) throw new IllegalArgumentException("Empty input");
        return parseReference(value, true);
    }

    private static DockerRef parseHubUrl(String value) {
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            if (host == null) throw new IllegalArgumentException("Invalid URL");
            host = host.toLowerCase(Locale.ROOT);
            if (!(host.equals("hub.docker.com") || host.equals("www.hub.docker.com") || host.equals("registry.hub.docker.com"))) {
                throw new IllegalArgumentException("Only hub.docker.com links are supported here");
            }
            String path = uri.getPath();
            if (path == null) path = "";
            String[] parts = path.split("/");
            java.util.List<String> segments = new java.util.ArrayList<>();
            for (String s : parts) if (!s.isEmpty()) segments.add(s);

            String repo;
            if (segments.size() >= 2 && "_".equals(segments.get(0))) {
                repo = segments.get(1);
            } else if (segments.size() >= 3 && "r".equals(segments.get(0))) {
                repo = segments.get(1) + "/" + segments.get(2);
            } else if (segments.size() == 1) {
                repo = segments.get(0);
            } else {
                throw new IllegalArgumentException("Could not find an image name in this Hub link");
            }

            String tag = null;
            String query = uri.getRawQuery();
            if (query != null) {
                for (String pair : query.split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq <= 0) continue;
                    String k = pair.substring(0, eq);
                    String v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                    if (("tag".equals(k) || "name".equals(k)) && TAG_PATTERN.matcher(v).matches()) {
                        tag = v;
                        break;
                    }
                }
            }
            boolean implicit = (tag == null);
            if (tag == null) tag = "latest";
            String lowerRepo = repo.toLowerCase(Locale.ROOT);
            String apiRepo = lowerRepo.contains("/") ? lowerRepo : "library/" + lowerRepo;
            validateRepo(apiRepo);
            String displayRepo = apiRepo.startsWith("library/") ? apiRepo.substring("library/".length()) : apiRepo;
            return new DockerRef(apiRepo, tag, displayRepo, implicit);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid Docker Hub link: " + e.getMessage());
        }
    }

    private static DockerRef parseReference(String value, boolean allowHubPageHint) {
        if (value.contains("@")) {
            throw new IllegalArgumentException("Digest references are not supported; use a tag such as :latest");
        }
        int lastSlash = value.lastIndexOf('/');
        int colon = value.lastIndexOf(':');
        String repoPart;
        String tag;
        if (colon > lastSlash) {
            repoPart = value.substring(0, colon);
            tag = value.substring(colon + 1);
        } else {
            repoPart = value;
            tag = "latest";
        }
        if (repoPart.isEmpty()) throw new IllegalArgumentException("Missing image name");
        if (tag.isEmpty()) tag = "latest";
        if (!TAG_PATTERN.matcher(tag).matches()) {
            throw new IllegalArgumentException("Invalid tag: " + tag);
        }
        String lowerRepo = repoPart.toLowerCase(Locale.ROOT);
        if (lowerRepo.contains("//") || lowerRepo.startsWith("/") || lowerRepo.endsWith("/")) {
            throw new IllegalArgumentException("Invalid image name");
        }
        String apiRepo = lowerRepo.contains("/") ? lowerRepo : "library/" + lowerRepo;
        validateRepo(apiRepo);
        String displayRepo = apiRepo.startsWith("library/") ? apiRepo.substring("library/".length()) : apiRepo;
        return new DockerRef(apiRepo, tag, displayRepo, false);
    }

    private static void validateRepo(String repo) {
        if (repo.length() > 255 || !REPO_PATTERN.matcher(repo).matches()) {
            throw new IllegalArgumentException("Invalid repository name");
        }
        // Reject path traversal just in case (regex already forbids it, this is defensive).
        if (repo.contains("..")) throw new IllegalArgumentException("Invalid repository name");
    }
}
