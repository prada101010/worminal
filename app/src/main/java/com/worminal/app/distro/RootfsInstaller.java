package com.worminal.app.distro;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;

import com.worminal.app.net.Http;
import com.worminal.app.net.ParallelDownloader;
import com.worminal.app.util.FileUtilsX;
import com.worminal.app.util.Prefs;
import com.worminal.app.util.WorminalDirs;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class RootfsInstaller {

    public interface Callback {
        void onUpdate(String status, String detail, boolean indeterminate, int permille);
    }

    private RootfsInstaller() {}

    private static void report(Callback cb, String status, String detail, boolean indeterminate, int permille) {
        if (cb == null) return;
        try {
            cb.onUpdate(status, detail == null ? "" : detail, indeterminate, Math.max(0, Math.min(1000, permille)));
        } catch (Throwable ignored) {
        }
    }

    public static DistroManager.Distro installDocker(Context context, String id, String displayName,
                                                    DockerRef ref, Callback cb,
                                                    ParallelDownloader.CancelSignal cancel) throws IOException {
        return installDocker(context, id, displayName, ref, false, cb, cancel);
    }

    public static DistroManager.Distro installDocker(Context context, String id, String displayName,
                                                    DockerRef ref, boolean update, Callback cb,
                                                    ParallelDownloader.CancelSignal cancel) throws IOException {
        final String safeId = FileUtilsX.sanitizeId(id);
        File live = WorminalDirs.rootfs(context, safeId);
        DistroManager.Distro existing = new DistroManager(context).get(safeId);
        if (update && existing == null) throw new IOException("This distro is no longer installed");
        report(cb, context.getString(com.worminal.app.R.string.progress_fetching_manifest), ref.displayRef(), true, 0);
        if (cancel.isCancelled()) throw new ParallelDownloader.CancelledException();

        String token = DockerRegistryClient.getToken(ref.apiRepo);
        DockerRegistryClient.ResolvedImage image = DockerRegistryClient.resolve(
            ref.apiRepo, ref.tag, token, WorminalDirs.currentAbi());
        if (cancel.isCancelled()) throw new ParallelDownloader.CancelledException();

        Prefs prefs = Prefs.get(context);
        boolean turbo = prefs.isNetworkTurbo();
        int layerParallelism = turbo ? 3 : 1;
        int connectionsPerLayer = turbo ? 3 : 1;
        long totalSize = image.totalSize;

        File base = WorminalDirs.rootfsBase(context);
        FileUtilsX.mkdirs(base);
        File staging = new File(base, ".staging-" + safeId);
        FileUtilsX.deleteRecursively(staging);
        FileUtilsX.mkdirs(staging);

        File cache = WorminalDirs.layersCache(context);
        FileUtilsX.mkdirs(cache);

        Map<String, String> headers = DockerRegistryClient.authHeaders(token);
        List<File> layerFiles = new ArrayList<>();
        for (DockerRegistryClient.Layer layer : image.layers) {
            layerFiles.add(new File(cache, digestHex(layer.digest) + ".layer"));
        }

        final AtomicBoolean abort = new AtomicBoolean(false);
        ParallelDownloader.CancelSignal effectiveCancel = () -> cancel.isCancelled() || abort.get();
        try {
            final AtomicReference<Throwable> firstError = new AtomicReference<>();
            final java.util.concurrent.atomic.AtomicLong totalDone = new java.util.concurrent.atomic.AtomicLong(0);
            final long[] lastUiReport = {0L};
            String downloadStatus = context.getString(com.worminal.app.R.string.progress_downloading_layers);

            int layerCount = image.layers.size();
            ThreadFactory tf = r -> {
                Thread t = new Thread(r, "worminal-layer");
                t.setDaemon(true);
                return t;
            };
            ExecutorService pool = Executors.newFixedThreadPool(Math.min(layerParallelism, Math.max(1, layerCount)), tf);
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < layerCount; i++) {
                final int index = i;
                final DockerRegistryClient.Layer layer = image.layers.get(i);
                final File target = layerFiles.get(i);
                futures.add(pool.submit(() -> {
                    if (effectiveCancel.isCancelled()) return;
                    try {
                        downloadLayer(ref.apiRepo, layer, target, headers, connectionsPerLayer, effectiveCancel,
                            delta -> {
                                long done = totalDone.addAndGet(delta);
                                long now = System.currentTimeMillis();
                                if (now - lastUiReport[0] < 130 && (totalSize <= 0 || done < totalSize)) return;
                                lastUiReport[0] = now;
                                boolean indeterminate = totalSize <= 0;
                                int permille = indeterminate ? 450 : 300 + (int) (400 * Math.min(1.0, done / (double) totalSize));
                                String detail = indeterminate
                                    ? FileUtilsX.humanBytes(done)
                                    : FileUtilsX.humanBytes(done) + " / " + FileUtilsX.humanBytes(totalSize);
                                report(cb, downloadStatus, detail, indeterminate, permille);
                            });
                    } catch (Throwable t) {
                        if (!(t instanceof ParallelDownloader.CancelledException)) {
                            firstError.compareAndSet(null, t);
                            abort.set(true);
                        }
                    }
                }));
            }
            pool.shutdown();
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    abort.set(true);
                    throw new ParallelDownloader.CancelledException();
                } catch (Exception ignored) {
                }
            }
            if (cancel.isCancelled()) throw new ParallelDownloader.CancelledException();
            Throwable err = firstError.get();
            if (err != null) {
                if (err instanceof IOException) throw (IOException) err;
                throw new IOException("Download failed: " + err.getMessage(), err);
            }
            report(cb, downloadStatus, totalSize > 0
                    ? FileUtilsX.humanBytes(totalSize) + " / " + FileUtilsX.humanBytes(totalSize)
                    : context.getString(com.worminal.app.R.string.progress_preparing),
                totalSize <= 0, 700);

            /* Layer order matters: later layers replace earlier files. */
            long extractedBytesTotal = 0;
            for (int i = 0; i < layerCount; i++) {
                if (cancel.isCancelled()) throw new ParallelDownloader.CancelledException();
                final int index = i;
                final File layerFile = layerFiles.get(i);
                final long layerSize = image.layers.get(i).size;
                final int basePermille = 700 + (int) (250.0 * i / layerCount);
                final int nextPermille = 700 + (int) (250.0 * (i + 1) / layerCount);
                final String status = context.getString(com.worminal.app.R.string.progress_extracting_layer,
                    i + 1, layerCount, "").trim();
                report(cb, status, FileUtilsX.humanBytes(extractedBytesTotal), false, basePermille);
                final long[] totalForProgress = {extractedBytesTotal};
                TarExtractor.extract(layerFile, staging, (bytesExtracted, currentPath) -> {
                    long value = totalForProgress[0] + Math.max(0, bytesExtracted);
                    double fraction = 0;
                    if (layerSize > 0) fraction = Math.min(0.96, bytesExtracted / (double) (layerSize * 3L));
                    int permille = basePermille + (int) ((nextPermille - basePermille) * fraction);
                    String p = currentPath == null ? "" : currentPath;
                    if (p.length() > 90) p = "…" + p.substring(p.length() - 89);
                    report(cb, status, FileUtilsX.humanBytes(value) + (p.isEmpty() ? "" : "  •  " + p), false, permille);
                }, cancel);
                try {
                    extractedBytesTotal += Math.max(layerSize, layerFile.length());
                } catch (Throwable ignored) {
                }
                if (layerFile.exists()) layerFile.delete();
                report(cb, status, FileUtilsX.humanBytes(extractedBytesTotal), false, nextPermille);
            }

            report(cb, context.getString(com.worminal.app.R.string.progress_preparing), "", true, 955);
            if (cancel.isCancelled()) throw new ParallelDownloader.CancelledException();
            prepareRootfs(context, staging);
            report(cb, context.getString(com.worminal.app.R.string.progress_preserving_files), "", true, 970);
            ImageUpdate.record(staging, cancel::isCancelled);
            if (update) ImageUpdate.preserve(live, staging, cancel::isCancelled);
            com.worminal.app.runtime.GuestShell.find(staging);
            if (cancel.isCancelled()) throw new ParallelDownloader.CancelledException();
            ImageUpdate.commit(staging, live, update);
            File finalDir = live;
            long size = FileUtilsX.directorySize(finalDir);
            boolean musl = detectMusl(finalDir) || DistroManager.isKnownMuslRepo(ref.apiRepo);
            report(cb, context.getString(com.worminal.app.R.string.progress_success_title, displayName), "", false, 1000);
            return new DistroManager.Distro(safeId, displayName, ref.displayRef(), musl,
                update ? existing.installedAt : System.currentTimeMillis(), size);
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("Installation failed: " + t.getMessage(), t);
        } finally {
            FileUtilsX.deleteRecursively(staging);
            for (File layerFile : layerFiles) {
                if (layerFile.exists()) layerFile.delete();
                File part = new File(layerFile.getParentFile(), layerFile.getName() + ".part");
                if (part.exists()) part.delete();
            }
        }
    }

    private interface DeltaListener {
        void onDelta(long bytes);
    }

    private static void downloadLayer(String apiRepo, DockerRegistryClient.Layer layer, File target,
                                      Map<String, String> headers, int connections,
                                      ParallelDownloader.CancelSignal cancel,
                                      DeltaListener listener) throws IOException {
        File parent = target.getParentFile();
        if (parent != null) FileUtilsX.mkdirs(parent);
        /* A previous attempt may have left a complete layer. */
        if (target.isFile() && (layer.size <= 0 || target.length() == layer.size)) {
            if (verifySha256(target, layer.digest)) {
                if (layer.size > 0) listener.onDelta(layer.size);
                return;
            }
            target.delete();
        }
        final long[] lastReported = {0L};
        String url = DockerRegistryClient.blobUrl(apiRepo, layer.digest);
        ParallelDownloader.ProgressListener progress = (done, total) -> {
            long delta = done - lastReported[0];
            if (delta > 0) {
                lastReported[0] = done;
                listener.onDelta(delta);
            }
        };
        try {
            ParallelDownloader.download(url, headers, target, layer.size, connections, progress, cancel);
        } catch (Http.StatusException e) {
            if (e.statusCode != 401 || cancel.isCancelled()) throw e;
            Map<String, String> refreshed = DockerRegistryClient.authHeaders(DockerRegistryClient.getToken(apiRepo));
            /* Retain reported progress to avoid counting bytes twice on retry. */
            ParallelDownloader.download(url, refreshed, target, layer.size, connections, progress, cancel);
        }
        if (cancel.isCancelled()) throw new ParallelDownloader.CancelledException();
        if (!verifySha256(target, layer.digest)) {
            target.delete();
            throw new IOException("Layer checksum mismatch for " + layer.digest);
        }
    }

    private static String digestHex(String digest) {
        String d = digest == null ? "" : digest;
        int colon = d.indexOf(':');
        if (colon >= 0) d = d.substring(colon + 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d.length(); i++) {
            char c = d.charAt(i);
            if ((c >= 'a' && c <= 'f') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.length() > 0 ? sb.toString() : FileUtilsX.shortHash(digest);
    }

    private static boolean verifySha256(File file, String digest) {
        String expected = digest;
        int colon = expected.indexOf(':');
        if (colon >= 0) expected = expected.substring(colon + 1);
        expected = expected.toLowerCase(Locale.ROOT);
        try (java.io.InputStream in = new java.io.FileInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) != -1) md.update(buffer, 0, read);
            byte[] hash = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString().equals(expected);
        } catch (Exception e) {
            return false;
        }
    }

    public static DistroManager.Distro installArchive(Context context, File archive, String id,
                                                      String displayName, String sourceRef, boolean muslHint,
                                                      Callback cb, ParallelDownloader.CancelSignal cancel) throws IOException {
        String safeId = FileUtilsX.sanitizeId(id);
        File base = WorminalDirs.rootfsBase(context);
        FileUtilsX.mkdirs(base);
        File staging = new File(base, ".staging-" + safeId);
        FileUtilsX.deleteRecursively(staging);
        FileUtilsX.mkdirs(staging);
        try {
            report(cb, context.getString(com.worminal.app.R.string.progress_extracting, "").trim(), archive.getName(), true, 50);
            final int[] last = {0};
            TarExtractor.extract(archive, staging, (bytes, path) -> {
                String p = path == null ? "" : path;
                if (p.length() > 90) p = "…" + p.substring(p.length() - 89);
                report(cb, context.getString(com.worminal.app.R.string.progress_extracting, "").trim(),
                    FileUtilsX.humanBytes(bytes) + (p.isEmpty() ? "" : "  •  " + p), true, 500);
            }, cancel);
            if (cancel.isCancelled()) throw new ParallelDownloader.CancelledException();
            report(cb, context.getString(com.worminal.app.R.string.progress_preparing), "", true, 920);
            prepareRootfs(context, staging);
            if (cancel.isCancelled()) throw new ParallelDownloader.CancelledException();
            File finalDir = commitRootfs(context, staging, safeId);
            long size = FileUtilsX.directorySize(finalDir);
            boolean musl = muslHint || detectMusl(finalDir);
            report(cb, context.getString(com.worminal.app.R.string.progress_success_title, displayName), "", false, 1000);
            return new DistroManager.Distro(safeId, displayName, sourceRef == null ? "import" : sourceRef, musl,
                System.currentTimeMillis(), size);
        } finally {
            FileUtilsX.deleteRecursively(staging);
        }
    }

    private static File commitRootfs(Context context, File staging, String id) throws IOException {
        File finalDir = WorminalDirs.rootfs(context, id);
        File parent = finalDir.getParentFile();
        if (parent != null) FileUtilsX.mkdirs(parent);
        File backup = new File(parent, ".old-" + id + "-" + System.currentTimeMillis());
        boolean hadOld = false;
        if (finalDir.exists() || FileUtilsX.isSymlink(finalDir)) {
            try {
                move(finalDir, backup);
                hadOld = true;
            } catch (IOException e) {
                throw new IOException("Could not replace existing distro: " + e.getMessage());
            }
        }
        try {
            move(staging, finalDir);
        } catch (IOException e) {
            if (hadOld && backup.exists()) {
                try {
                    move(backup, finalDir);
                } catch (IOException ignored) {
                }
            }
            throw new IOException("Could not activate rootfs: " + e.getMessage());
        }
        if (hadOld) FileUtilsX.deleteRecursively(backup);
        return finalDir;
    }

    private static void move(File from, File to) throws IOException {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
            return;
        } catch (Throwable ignored) {
        }
        if (from.renameTo(to)) return;
        try {
            Files.move(from.toPath(), to.toPath());
        } catch (IOException e) {
            throw new IOException(e.getMessage());
        }
    }

    private static boolean detectMusl(File rootfs) {
        if (new File(rootfs, "etc/alpine-release").exists()) return true;
        File lib = new File(rootfs, "lib");
        File[] children = lib.listFiles();
        if (children != null) {
            for (File child : children) {
                String n = child.getName();
                if (n.startsWith("ld-musl-") || n.startsWith("libc.musl-")) return true;
            }
        }
        File usrLib = new File(rootfs, "usr/lib");
        children = usrLib.listFiles();
        if (children != null) {
            for (File child : children) {
                String n = child.getName();
                if (n.startsWith("ld-musl-") || n.startsWith("libc.musl-")) return true;
            }
        }
        return false;
    }

    private static void prepareRootfs(Context context, File rootfs) throws IOException {
        ensureGuestDir(rootfs, "root", 0700);
        ensureGuestDir(rootfs, "tmp", 01777);
        ensureGuestDir(rootfs, "var/tmp", 01777);
        ensureGuestDir(rootfs, "dev", 0755);
        ensureGuestDir(rootfs, "dev/shm", 01777);
        ensureGuestDir(rootfs, "proc", 0755);
        ensureGuestDir(rootfs, "sys", 0755);
        ensureGuestDir(rootfs, "etc", 0755);
        ensureGuestDir(rootfs, "run", 0755);
        ensureGuestDir(rootfs, "run/lock", 01777);
        ensureGuestDir(rootfs, "var/run", 0755);

        writeGuestFile(rootfs, "etc/resolv.conf", buildResolvConf(context));
        writeGuestFile(rootfs, "etc/hosts",
            "127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n");
        writeGuestFile(rootfs, "etc/hostname", "worminal\n");

        /* PRoot cannot support apt's privilege-dropping sandbox. */
        try {
            File aptDir = resolveGuest(rootfs, "etc/apt", false);
            if (aptDir.isDirectory()) {
                ensureGuestDir(rootfs, "etc/apt/apt.conf.d", 0755);
                writeGuestFile(rootfs, "etc/apt/apt.conf.d/99worminal-sandbox",
                    "APT::Sandbox::User \"root\";\n");
            }
        } catch (Throwable ignored) {
        }
    }

    private static String buildResolvConf(Context context) {
        Set<String> servers = new LinkedHashSet<>();
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network active = cm.getActiveNetwork();
                LinkProperties lp = active != null ? cm.getLinkProperties(active) : null;
                if (lp != null) {
                    for (InetAddress addr : lp.getDnsServers()) {
                        if (addr != null) {
                            String host = addr.getHostAddress();
                            if (host != null && !host.isEmpty()) {
                                int pct = host.indexOf('%');
                                if (pct > 0) host = host.substring(0, pct);
                                servers.add(host);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (servers.isEmpty()) {
            servers.add("1.1.1.1");
            servers.add("8.8.8.8");
        }
        List<String> list = new ArrayList<>(servers);
        if (list.size() == 1) {
            list.add("1.1.1.1".equals(list.get(0)) ? "8.8.8.8" : "1.1.1.1");
        }
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            sb.append("nameserver ").append(s).append('\n');
        }
        sb.append("options timeout:2 attempts:2\n");
        return sb.toString();
    }

    private static void ensureGuestDir(File root, String relative, int mode) throws IOException {
        File dir = resolveGuest(root, relative, true);
        if (!dir.isDirectory()) {
            if (dir.exists() || FileUtilsX.isSymlink(dir)) FileUtilsX.deleteRecursively(dir);
            FileUtilsX.mkdirs(dir);
        }
        FileUtilsX.chmod(dir, mode);
    }

    private static void writeGuestFile(File root, String relative, String content) throws IOException {
        int slash = relative.lastIndexOf('/');
        String parentRel = slash > 0 ? relative.substring(0, slash) : "";
        String name = slash >= 0 ? relative.substring(slash + 1) : relative;
        File parent = resolveGuest(root, parentRel, true);
        File target = new File(parent, name);
        if (FileUtilsX.isSymlink(target) || target.exists()) {
            FileUtilsX.deleteRecursively(target);
        }
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
        FileUtilsX.chmod(target, 0644);
    }

    /* Absolute symlinks resolve from the guest root. */
    private static File resolveGuest(File root, String relative, boolean createDirs) throws IOException {
        if (relative == null || relative.isEmpty()) return root;
        List<String> pending = new ArrayList<>();
        for (String seg : relative.replace('\\', '/').split("/")) {
            if (!seg.isEmpty() && !".".equals(seg)) pending.add(seg);
        }
        List<String> resolved = new ArrayList<>();
        int expansions = 0;
        while (!pending.isEmpty()) {
            String component = pending.remove(0);
            if (component.isEmpty() || ".".equals(component)) continue;
            if ("..".equals(component)) {
                if (!resolved.isEmpty()) resolved.remove(resolved.size() - 1);
                continue;
            }
            File candidate = buildPath(root, resolved, component);
            if (FileUtilsX.isSymlink(candidate)) {
                if (++expansions > 64) throw new IOException("Too many symlink expansions");
                String target = Files.readSymbolicLink(candidate.toPath()).toString().replace('\\', '/');
                if (target.isEmpty() || target.indexOf('\0') >= 0) throw new IOException("Invalid symlink");
                if (target.startsWith("/")) resolved.clear();
                List<String> targetParts = new ArrayList<>();
                for (String seg : target.split("/")) {
                    if (!seg.isEmpty() && !".".equals(seg)) targetParts.add(seg);
                }
                pending.addAll(0, targetParts);
                continue;
            }
            if (candidate.exists()) {
                if (!candidate.isDirectory()) {
                    if (createDirs) {
                        FileUtilsX.deleteRecursively(candidate);
                        FileUtilsX.mkdirs(candidate);
                    } else {
                        throw new IOException("Not a directory: " + candidate);
                    }
                }
            } else if (createDirs) {
                FileUtilsX.mkdirs(candidate);
                FileUtilsX.chmod(candidate, 0755);
            }
            resolved.add(component);
        }
        File result = root;
        for (String part : resolved) result = new File(result, part);
        return result;
    }

    private static File buildPath(File root, List<String> parts, String extra) {
        File f = root;
        for (String p : parts) f = new File(f, p);
        return new File(f, extra);
    }
}
