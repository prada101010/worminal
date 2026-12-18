package com.worminal.app.util;

import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Locale;

/** Small filesystem helpers used across bootstrap, extraction and the DocumentsProvider. */
public final class FileUtilsX {

    private FileUtilsX() {}

    public static boolean isSymlink(File file) {
        try {
            return Files.isSymbolicLink(file.toPath());
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean deleteRecursively(File file) {
        if (file == null) return true;
        try {
            if (!isSymlink(file) && file.isDirectory()) {
                File[] children = file.listFiles();
                if (children != null) {
                    for (File child : children) deleteRecursively(child);
                }
            }
            return file.delete() || !file.exists();
        } catch (Throwable t) {
            return false;
        }
    }

    public static void mkdirs(File dir) throws IOException {
        if (dir.isDirectory()) return;
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("Could not create directory: " + dir);
        }
    }

    public static void chmod(File file, int mode) {
        try {
            Os.chmod(file.getAbsolutePath(), mode);
        } catch (Throwable ignored) {
            // Best effort; file permissions can be unavailable on some filesystems.
        }
    }

    /** Makes sure the owner has read/write/execute bits matching group/other bits. */
    public static int normalizeMode(int mode, boolean directory) {
        int result = mode & 0777;
        if (result == 0) result = directory ? 0755 : 0644;
        if ((result & 0444) != 0) result |= 0400;
        if ((result & 0222) != 0) result |= 0200;
        if ((result & 0111) != 0) result |= 0100;
        if (directory) result |= 0700;
        return result;
    }

    public static String sanitizeId(String raw) {
        if (raw == null) raw = "distro";
        String lower = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-");
        lower = lower.replaceAll("^[-.]+", "").replaceAll("[-.]+$", "");
        if (lower.isEmpty()) lower = "distro";
        if (lower.length() > 40) lower = lower.substring(0, 40);
        return lower;
    }

    public static String shortHash(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((input == null ? "" : input).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 4; i++) sb.append(String.format(Locale.ROOT, "%02x", digest[i]));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input == null ? 0 : input.hashCode());
        }
    }

    public static String humanBytes(long bytes) {
        if (bytes < 0) return "";
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    public static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[65536];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        out.flush();
    }

    public static void copyFile(File source, File target) throws IOException {
        File parent = target.getParentFile();
        if (parent != null) mkdirs(parent);
        try (InputStream in = new FileInputStream(source); OutputStream out = new FileOutputStream(target)) {
            copyStream(in, out);
        }
    }

    public static long directorySize(File file) {
        if (file == null || !file.exists()) return 0;
        if (isSymlink(file)) return 0;
        if (file.isFile()) return file.length();
        long size = 0;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) size += directorySize(child);
        }
        return size;
    }

    /** True if candidate is equal to or inside base after canonicalization. */
    public static boolean isInside(File base, File candidate) {
        try {
            String basePath = base.getCanonicalPath();
            String candidatePath = candidate.getCanonicalPath();
            if (candidatePath.equals(basePath)) return true;
            String prefix = basePath.endsWith(File.separator) ? basePath : basePath + File.separator;
            return candidatePath.startsWith(prefix);
        } catch (IOException e) {
            return false;
        }
    }

    /** Ensures an executable file has at least 0700 or 0755 permissions. */
    public static void makeExecutable(File file) {
        try {
            if (file.isFile()) Os.chmod(file.getAbsolutePath(), 0755);
        } catch (Throwable ignored) {
        }
    }

    public static boolean hasAnyExecuteBit(int mode) {
        return (mode & OsConstants.S_IXUSR) != 0 || (mode & OsConstants.S_IXGRP) != 0 || (mode & OsConstants.S_IXOTH) != 0;
    }
}
