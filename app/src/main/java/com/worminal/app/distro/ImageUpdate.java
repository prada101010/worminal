package com.worminal.app.distro;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;

public final class ImageUpdate {
    private static final String STATE = ".worminal-image.json";
    private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;

    private ImageUpdate() {}

    public static boolean hasBaseline(File root) {
        return Files.isRegularFile(root.toPath().resolve(STATE), NOFOLLOW);
    }

    public static void record(File root, BooleanSupplier cancelled) throws IOException {
        Map<String, String> files = scan(root.toPath(), cancelled);
        try {
            JSONObject state = new JSONObject();
            state.put("version", 1);
            state.put("files", new JSONObject(files));
            Path path = root.toPath().resolve(STATE);
            remove(path);
            Files.write(path, state.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IOException("Could not save the image file list", e);
        }
    }

    private static Map<String, String> baseline(Path root) throws IOException {
        Path path = root.resolve(STATE);
        if (!Files.exists(path, NOFOLLOW)) return null;
        if (!Files.isRegularFile(path, NOFOLLOW)) throw new IOException("The saved image file list is invalid");
        try {
            JSONObject state = new JSONObject(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
            if (state.getInt("version") != 1) throw new IOException("Unsupported image file list version");
            JSONObject files = state.getJSONObject("files");
            Map<String, String> result = new TreeMap<>();
            java.util.Iterator<String> keys = files.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                validate(key);
                result.put(key, files.getString(key));
            }
            return result;
        } catch (Exception e) {
            throw new IOException("Could not read the saved image file list. Your distro has not been changed.", e);
        }
    }

    public static void preserve(File live, File fresh, BooleanSupplier cancelled) throws IOException {
        Path source = live.toPath();
        Path target = fresh.toPath();
        Map<String, String> base = baseline(source);
        Map<String, String> current = scan(source, cancelled);

        /* Older installs have no baseline. Treat all existing files as local. */
        for (Map.Entry<String, String> entry : current.entrySet()) {
            checkCancelled(cancelled);
            String name = entry.getKey();
            if (base != null && entry.getValue().equals(base.get(name))) continue;
            copyEntry(source, target, name, cancelled);
        }
        if (base != null) {
            for (String name : base.keySet()) {
                checkCancelled(cancelled);
                if (!current.containsKey(name) && physicalParents(target, name)) remove(target.resolve(name));
            }
        }
        if (!current.equals(scan(source, cancelled))) {
            throw new IOException("Files changed during the update. Close apps using this distro and try again.");
        }
    }

    private static void copyEntry(Path source, Path target, String name, BooleanSupplier cancelled) throws IOException {
        Path relative = java.nio.file.Paths.get(name);
        Path parent = target;
        Path sourceParent = source;
        for (int i = 0; i < relative.getNameCount() - 1; i++) {
            String part = relative.getName(i).toString();
            parent = parent.resolve(part);
            sourceParent = sourceParent.resolve(part);
            if (!Files.isDirectory(parent, NOFOLLOW)) {
                remove(parent);
                Files.createDirectory(parent);
                Files.setPosixFilePermissions(parent, Files.getPosixFilePermissions(sourceParent, NOFOLLOW));
            }
        }
        Path from = source.resolve(name);
        Path to = target.resolve(name);
        if (Files.isSymbolicLink(from)) {
            remove(to);
            Files.createSymbolicLink(to, Files.readSymbolicLink(from));
        } else if (Files.isDirectory(from, NOFOLLOW)) {
            if (!Files.isDirectory(to, NOFOLLOW)) {
                remove(to);
                Files.createDirectory(to);
            }
            Files.setPosixFilePermissions(to, Files.getPosixFilePermissions(from, NOFOLLOW));
        } else {
            remove(to);
            try (InputStream in = Files.newInputStream(from); OutputStream out = Files.newOutputStream(to)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    checkCancelled(cancelled);
                    out.write(buffer, 0, count);
                }
            }
            Files.setPosixFilePermissions(to, Files.getPosixFilePermissions(from, NOFOLLOW));
            Files.setLastModifiedTime(to, Files.getLastModifiedTime(from, NOFOLLOW));
        }
    }

    private static boolean physicalParents(Path root, String name) {
        Path relative = java.nio.file.Paths.get(name);
        Path current = root;
        for (int i = 0; i < relative.getNameCount() - 1; i++) {
            current = current.resolve(relative.getName(i));
            if (!Files.isDirectory(current, NOFOLLOW)) return false;
        }
        return true;
    }

    static Map<String, String> scan(Path root, BooleanSupplier cancelled) throws IOException {
        Map<String, String> files = new TreeMap<>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                checkCancelled(cancelled);
                if (!dir.equals(root)) files.put(root.relativize(dir).toString(), "d:" + mode(dir));
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                checkCancelled(cancelled);
                String name = root.relativize(file).toString();
                if (STATE.equals(name)) return FileVisitResult.CONTINUE;
                if (attrs.isSymbolicLink()) files.put(name, "l:" + Files.readSymbolicLink(file));
                else if (attrs.isRegularFile()) files.put(name, "f:" + mode(file) + ":" + digest(file, cancelled));
                else throw new IOException("Close apps using this file before updating: " + name);
                return FileVisitResult.CONTINUE;
            }
        });
        return files;
    }

    private static String mode(Path path) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(path, NOFOLLOW));
    }

    private static String digest(Path file, BooleanSupplier cancelled) throws IOException {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    checkCancelled(cancelled);
                    hash.update(buffer, 0, count);
                }
            }
            StringBuilder result = new StringBuilder();
            for (byte b : hash.digest()) result.append(String.format(java.util.Locale.ROOT, "%02x", b));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static void validate(String path) throws IOException {
        if (path.isEmpty() || path.startsWith("/") || STATE.equals(path)) throw new IOException("Invalid image path");
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) throw new IOException("Invalid image path");
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) throw new com.worminal.app.net.ParallelDownloader.CancelledException();
    }

    public static File previous(File live) {
        return new File(live.getParentFile(), ".previous-" + live.getName());
    }

    public static void commit(File fresh, File live, boolean keepPrevious) throws IOException {
        Path old = previous(live).toPath();
        boolean exists = Files.exists(live.toPath(), NOFOLLOW);
        if (exists) {
            remove(old);
            Files.move(live.toPath(), old, StandardCopyOption.ATOMIC_MOVE);
        }
        try {
            Files.move(fresh.toPath(), live.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            if (exists) Files.move(old, live.toPath(), StandardCopyOption.ATOMIC_MOVE);
            throw e;
        }
        if (!keepPrevious && exists) {
            try { remove(old); } catch (IOException ignored) { }
        }
    }

    public static void restore(File live) throws IOException {
        Path previous = previous(live).toPath();
        if (!Files.isDirectory(previous, NOFOLLOW)) throw new IOException("No previous image is available");
        Path discarded = live.toPath().resolveSibling(".restore-" + live.getName());
        remove(discarded);
        Files.move(live.toPath(), discarded, StandardCopyOption.ATOMIC_MOVE);
        try {
            Files.move(previous, live.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(discarded, live.toPath(), StandardCopyOption.ATOMIC_MOVE);
            throw e;
        }
        Files.move(discarded, previous, StandardCopyOption.ATOMIC_MOVE);
    }

    public static void recover(File live) throws IOException {
        Path restore = live.toPath().resolveSibling(".restore-" + live.getName());
        if (!Files.exists(live.toPath(), NOFOLLOW)) {
            Path saved = Files.exists(restore, NOFOLLOW) ? restore : previous(live).toPath();
            if (Files.exists(saved, NOFOLLOW)) Files.move(saved, live.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } else if (Files.exists(restore, NOFOLLOW)) {
            remove(previous(live).toPath());
            Files.move(restore, previous(live).toPath(), StandardCopyOption.ATOMIC_MOVE);
        }
    }

    static void remove(Path path) throws IOException {
        if (!Files.exists(path, NOFOLLOW)) return;
        Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
