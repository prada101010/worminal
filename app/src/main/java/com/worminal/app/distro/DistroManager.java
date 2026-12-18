package com.worminal.app.distro;

import android.content.Context;

import com.worminal.app.util.Prefs;
import com.worminal.app.util.WorminalDirs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class DistroManager {

    public static final class Distro {
        public String id;
        public String name;
        public String ref;
        public boolean musl;
        public long installedAt;
        public long sizeBytes;

        public Distro() {}

        public Distro(String id, String name, String ref, boolean musl, long installedAt, long sizeBytes) {
            this.id = id;
            this.name = name;
            this.ref = ref;
            this.musl = musl;
            this.installedAt = installedAt;
            this.sizeBytes = sizeBytes;
        }

        public String family() {
            return musl ? "musl" : "glibc";
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("ref", ref);
            o.put("musl", musl);
            o.put("installedAt", installedAt);
            o.put("sizeBytes", sizeBytes);
            return o;
        }

        static Distro fromJson(JSONObject o) {
            Distro d = new Distro();
            d.id = o.optString("id", "");
            d.name = o.optString("name", d.id);
            d.ref = o.optString("ref", "");
            d.musl = o.optBoolean("musl", false);
            d.installedAt = o.optLong("installedAt", 0);
            d.sizeBytes = o.optLong("sizeBytes", 0);
            return d;
        }
    }

    public static final class Curated {
        public final String id;
        public final String name;
        public final String ref;
        public final boolean musl;
        public final String description;

        Curated(String id, String name, String ref, boolean musl, String description) {
            this.id = id;
            this.name = name;
            this.ref = ref;
            this.musl = musl;
            this.description = description;
        }

        public String family() {
            return musl ? "musl" : "glibc";
        }
    }

    public static final List<Curated> CURATED = Collections.unmodifiableList(java.util.Arrays.asList(
        new Curated("debian", "Debian",
            "debian:stable-slim", false,
            "The default distro, using glibc and a small base image. Use apt to install Python, Node.js, compilers and other Linux packages."),
        new Curated("ubuntu", "Ubuntu 24.04 LTS",
            "ubuntu:24.04", false,
            "Based on Debian, with glibc and a large package selection. Tutorials and setup guides are widely available."),
        new Curated("fedora", "Fedora Linux",
            "fedora:latest", false,
            "Uses glibc and dnf, with recent packages and development tools."),
        new Curated("kali", "Kali Linux",
            "kalilinux/kali-rolling:latest", false,
            "A rolling distro for security work, using glibc. Install the tools you need with apt after setup."),
        new Curated("rocky", "Rocky Linux 9",
            "rockylinux:9-minimal", false,
            "Compatible with RHEL and built on glibc. This minimal image uses microdnf to keep the download small."),
        new Curated("alma", "AlmaLinux 9",
            "almalinux:9-minimal", false,
            "A community distro compatible with RHEL, using glibc and long-term support. The minimal image includes microdnf."),
        new Curated("alpine", "Alpine Linux",
            "alpine:latest", true,
            "A small distro using musl and the apk package manager. Programs that require glibc will not run natively."),
        new Curated("wolfi", "Wolfi",
            "cgr.dev/chainguard/wolfi-base:latest", false,
            "Chainguard\'s Wolfi base image, using glibc and apk. Downloaded from cgr.dev.")
    ));

    private final Context context;
    private final Prefs prefs;

    public DistroManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = Prefs.get(this.context);
    }

    public List<Distro> getInstalled() {
        List<Distro> list = new ArrayList<>();
        String json = prefs.getInstalledJson();
        if (json == null || json.isEmpty()) return list;
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                if (o == null) continue;
                Distro d = Distro.fromJson(o);
                if (d.id == null || d.id.isEmpty()) continue;
                if (!InstallManager.get(context).isBusy(d.id)) {
                    ImageUpdate.recover(WorminalDirs.rootfs(context, d.id));
                }
                if (!WorminalDirs.rootfs(context, d.id).isDirectory()) continue;
                list.add(d);
            }
        } catch (Exception ignored) {
        }
        Collections.sort(list, (a, b) -> Long.compare(a.installedAt, b.installedAt));
        return list;
    }

    public Distro get(String id) {
        if (id == null) return null;
        for (Distro d : getInstalled()) {
            if (id.equals(d.id)) return d;
        }
        return null;
    }

    public boolean isInstalled(String id) {
        return get(id) != null;
    }

    public void addOrUpdate(Distro distro) {
        List<Distro> list = getInstalledRawSafe();
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(distro.id)) {
                list.set(i, distro);
                replaced = true;
                break;
            }
        }
        if (!replaced) list.add(distro);
        save(list);
    }

    public void remove(String id) {
        List<Distro> list = getInstalledRawSafe();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(id)) {
                list.remove(i);
                break;
            }
        }
        save(list);
        if (id != null && id.equals(prefs.getActiveDistro())) {
            if (list.isEmpty()) {
                prefs.setActiveDistro(null);
            } else {
                prefs.setActiveDistro(list.get(0).id);
            }
        }
    }

    public Distro getActive() {
        List<Distro> list = getInstalled();
        if (list.isEmpty()) return null;
        String activeId = prefs.getActiveDistro();
        for (Distro d : list) {
            if (d.id.equals(activeId)) return d;
        }
        Distro first = list.get(0);
        prefs.setActiveDistro(first.id);
        return first;
    }

    public void setActive(String id) {
        prefs.setActiveDistro(id);
    }

    public String getActiveId() {
        return prefs.getActiveDistro();
    }

    private List<Distro> getInstalledRawSafe() {
        List<Distro> list = new ArrayList<>();
        String json = prefs.getInstalledJson();
        if (json == null || json.isEmpty()) return list;
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                if (o != null) list.add(Distro.fromJson(o));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private void save(List<Distro> list) {
        JSONArray array = new JSONArray();
        for (Distro d : list) {
            try {
                array.put(d.toJson());
            } catch (Exception ignored) {
            }
        }
        prefs.setInstalledJson(array.toString());
    }

    public static Curated curatedById(String id) {
        for (Curated c : CURATED) {
            if (c.id.equals(id)) return c;
        }
        return null;
    }

    public static Curated curatedByRef(String ref) {
        if (ref == null) return null;
        for (Curated c : CURATED) {
            if (c.ref.equalsIgnoreCase(ref)) return c;
        }
        return null;
    }

    public static boolean isKnownMuslRepo(String apiRepo) {
        if (apiRepo == null) return false;
        String lower = apiRepo.toLowerCase(Locale.ROOT);
        return lower.equals("library/alpine") || lower.equals("alpine")
            || lower.contains("alpine") || lower.contains("musl");
    }
}
