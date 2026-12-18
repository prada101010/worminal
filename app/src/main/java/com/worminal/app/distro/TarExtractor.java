package com.worminal.app.distro;

import com.worminal.app.net.ParallelDownloader;
import com.worminal.app.util.FileUtilsX;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

import io.airlift.compress.zstd.ZstdInputStream;
import org.tukaani.xz.XZInputStream;

/**
 * Pure-Java OCI/Docker layer and rootfs tarball extractor.
 *
 * Supports gzip, xz, zstd and uncompressed tar, PAX extended headers, GNU long names, symlinks,
 * hardlinks, and OCI whiteouts (.wh.name and .wh..wh..opq). Paths are resolved with guest-style
 * symlink semantics entirely inside the rootfs directory, so absolute symlinks inside an image can
 * never escape into Android's real filesystem.
 */
public final class TarExtractor {

    public interface Progress {
        void onProgress(long bytesExtracted, String currentPath);
    }

    private TarExtractor() {}

    public static void extract(File archive, File destination, Progress progress, ParallelDownloader.CancelSignal cancel)
        throws IOException {
        FileUtilsX.mkdirs(destination);
        File rootCanonical = destination.getCanonicalFile();

        try (InputStream raw = new BufferedInputStream(new FileInputStream(archive), 131072)) {
            raw.mark(16);
            byte[] magic = new byte[6];
            int n = readUpTo(raw, magic, 0, 6);
            raw.reset();

            InputStream in;
            if (n >= 2 && (magic[0] & 0xff) == 0x1f && (magic[1] & 0xff) == 0x8b) {
                in = new GZIPInputStream(raw, 131072);
            } else if (n >= 6 && (magic[0] & 0xff) == 0xfd && (magic[1] & 0xff) == 0x37
                && (magic[2] & 0xff) == 0x7a && (magic[3] & 0xff) == 0x58
                && (magic[4] & 0xff) == 0x5a && (magic[5] & 0xff) == 0x00) {
                in = new XZInputStream(raw, 131072);
            } else if (n >= 4 && (magic[0] & 0xff) == 0x28 && (magic[1] & 0xff) == 0xb5
                && (magic[2] & 0xff) == 0x2f && (magic[3] & 0xff) == 0xfd) {
                in = new ZstdInputStream(raw);
            } else {
                in = raw;
            }
            try {
                extractStream(in, rootCanonical, progress, cancel);
            } finally {
                if (in != raw) {
                    try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private static int readUpTo(InputStream in, byte[] buf, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int r = in.read(buf, off + total, len - total);
            if (r == -1) break;
            total += r;
        }
        return total;
    }

    private static final int BLOCK = 512;

    private static void extractStream(InputStream in, File root, Progress progress,
                                      ParallelDownloader.CancelSignal cancel) throws IOException {
        byte[] header = new byte[BLOCK];
        String longName = null;
        String longLink = null;
        Map<String, String> nextPax = new HashMap<>();
        Map<String, String> globalPax = new HashMap<>();
        long totalPayload = 0;
        long lastProgress = 0;
        int entries = 0;
        boolean sawEntry = false;
        Set<String> seenPaths = new HashSet<>();

        while (true) {
            if (cancel != null && cancel.isCancelled()) throw new ParallelDownloader.CancelledException();
            int read = readBlock(in, header);
            if (read == 0) break;
            if (read < BLOCK) throw new IOException("Truncated tar header");
            if (isZeroBlock(header)) break;

            verifyChecksum(header);

            char type = (char) (header[156] & 0xff);
            String name = cString(header, 0, 100);
            String prefix = cString(header, 345, 155);
            String headerMagic = cString(header, 257, 8);
            if (prefix != null && !prefix.isEmpty() && headerMagic != null && headerMagic.startsWith("ustar")) {
                name = prefix + "/" + name;
            }
            long headerSize = parseNumeric(header, 124, 12);
            if (headerSize < 0) throw new IOException("Negative tar entry size");
            long mtime = parseNumeric(header, 136, 12);
            int mode = (int) (parseNumeric(header, 100, 8) & 07777);
            String linkName = cString(header, 157, 100);

            // Metadata entries that modify the next real entry.
            if (type == 'x' || type == 'g') {
                if (headerSize > 16 * 1024 * 1024) throw new IOException("PAX header too large");
                byte[] data = readData(in, (int) headerSize);
                skipPadding(in, headerSize);
                totalPayload += headerSize + padding(headerSize);
                Map<String, String> attrs = parsePax(data);
                if (type == 'g') globalPax.putAll(attrs);
                else nextPax.putAll(attrs);
                reportProgress(progress, totalPayload, name, lastProgress, true);
                lastProgress = System.currentTimeMillis();
                entries++;
                continue;
            }
            if (type == 'L' || type == 'K') {
                if (headerSize > 1024 * 1024) throw new IOException("GNU long name too large");
                byte[] data = readData(in, (int) headerSize);
                skipPadding(in, headerSize);
                totalPayload += headerSize + padding(headerSize);
                String value = new String(data, StandardCharsets.UTF_8);
                int nul = value.indexOf('\0');
                if (nul >= 0) value = value.substring(0, nul);
                if (type == 'L') longName = value;
                else longLink = value;
                lastProgress = System.currentTimeMillis();
                entries++;
                continue;
            }

            Map<String, String> pax = new HashMap<>(globalPax);
            pax.putAll(nextPax);
            nextPax.clear();
            String paxPath = pax.get("path");
            String paxLink = pax.get("linkpath");
            String paxSize = pax.get("size");

            String entryPath = paxPath != null ? paxPath : (longName != null ? longName : name);
            String entryLink = paxLink != null ? paxLink : (longLink != null ? longLink : linkName);
            long size = headerSize;
            if (paxSize != null) {
                try {
                    size = Long.parseLong(paxSize.trim());
                } catch (NumberFormatException e) {
                    throw new IOException("Invalid PAX size: " + paxSize);
                }
            }
            if (size < 0) throw new IOException("Negative tar entry size");
            long paxMtime = mtime;
            if (pax.containsKey("mtime")) {
                try {
                    paxMtime = (long) Double.parseDouble(pax.get("mtime").trim());
                } catch (Exception ignored) {
                }
            }
            long dataSize = size;
            long paddedSize = dataSize + padding(dataSize);

            // GNU long names apply to the next real entry only.
            String longNameForEntry = longName;
            longName = null;
            longLink = null;

            List<String> parts = normalizeArchivePath(entryPath);
            if (parts == null || parts.isEmpty()) {
                // Root directory entry ("./" etc.) or unrepresentable path: consume and ignore.
                skipFully(in, paddedSize, cancel);
                totalPayload += paddedSize;
                reportProgress(progress, totalPayload, entryPath, lastProgress, false);
                lastProgress = System.currentTimeMillis();
                entries++;
                continue;
            }
            String normalized = join(parts);
            String baseName = parts.get(parts.size() - 1);
            String parentRel = parts.size() > 1 ? join(parts.subList(0, parts.size() - 1)) : "";

            // OCI whiteouts.
            if (".wh..wh..opq".equals(baseName)) {
                File parentDir = resolveDirectory(root, parentRel, true);
                if (parentDir != null && parentDir.isDirectory()) {
                    File[] children = parentDir.listFiles();
                    if (children != null) {
                        for (File child : children) FileUtilsX.deleteRecursively(child);
                    }
                }
                skipFully(in, paddedSize, cancel);
                totalPayload += paddedSize;
                entries++;
                continue;
            }
            if (baseName.startsWith(".wh.")) {
                String hidden = baseName.substring(4);
                if (!hidden.isEmpty() && !".".equals(hidden) && !"..".equals(hidden)) {
                    File parentDir = resolveDirectory(root, parentRel, true);
                    if (parentDir != null) {
                        File victim = new File(parentDir, hidden);
                        if (victim.exists() || FileUtilsX.isSymlink(victim)) {
                            FileUtilsX.deleteRecursively(victim);
                        }
                    }
                }
                skipFully(in, paddedSize, cancel);
                totalPayload += paddedSize;
                entries++;
                continue;
            }

            sawEntry = true;
            if (++entries > 2_000_000) throw new IOException("Too many tar entries");

            switch (type) {
                case 0:
                case '0':
                case '7': {
                    File parentDir = resolveDirectory(root, parentRel, true);
                    File target = new File(parentDir, baseName);
                    prepareTargetForFile(target);
                    writeFile(in, target, dataSize, cancel);
                    applyMode(target, mode, false);
                    if (paxMtime > 0) target.setLastModified(paxMtime * 1000L);
                    break;
                }
                case '5': {
                    File dir = resolveDirectory(root, normalized, true);
                    applyMode(dir, mode, true);
                    skipFully(in, paddedSize, cancel);
                    break;
                }
                case '2': {
                    File parentDir = resolveDirectory(root, parentRel, true);
                    File target = new File(parentDir, baseName);
                    removeExisting(target);
                    String symlinkTarget = entryLink == null ? "" : entryLink;
                    if (symlinkTarget.isEmpty() || symlinkTarget.indexOf('\0') >= 0) {
                        throw new IOException("Invalid symlink target for " + normalized);
                    }
                    try {
                        Files.createSymbolicLink(target.toPath(), java.nio.file.Paths.get(symlinkTarget));
                    } catch (IOException | UnsupportedOperationException e) {
                        throw new IOException("Could not create symlink " + normalized + " -> " + symlinkTarget + ": " + e.getMessage());
                    }
                    skipFully(in, paddedSize, cancel);
                    break;
                }
                case '1': {
                    File parentDir = resolveDirectory(root, parentRel, true);
                    File target = new File(parentDir, baseName);
                    List<String> linkParts = normalizeArchivePath(entryLink);
                    if (linkParts == null || linkParts.isEmpty()) {
                        throw new IOException("Invalid hardlink target for " + normalized);
                    }
                    File source = resolveEntryPath(root, join(linkParts));
                    if (!source.exists() && !FileUtilsX.isSymlink(source)) {
                        throw new IOException("Hardlink target missing for " + normalized + ": " + join(linkParts));
                    }
                    removeExisting(target);
                    try {
                        Files.createLink(target.toPath(), source.toPath());
                    } catch (Throwable linkError) {
                        // Some Android filesystems disallow hardlinks; fall back to a copy.
                        if (FileUtilsX.isSymlink(source)) {
                            String targetOfLink = Files.readSymbolicLink(source.toPath()).toString();
                            Files.createSymbolicLink(target.toPath(), java.nio.file.Paths.get(targetOfLink));
                        } else if (source.isFile()) {
                            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                        } else {
                            throw new IOException("Could not create hardlink " + normalized);
                        }
                    }
                    skipFully(in, paddedSize, cancel);
                    break;
                }
                case '3':
                case '4':
                case '6': {
                    // Device nodes and FIFOs cannot be created by an unprivileged Android app.
                    skipFully(in, paddedSize, cancel);
                    break;
                }
                case 'S': {
                    // GNU sparse file. Extremely rare in base images; skip payload safely.
                    skipFully(in, paddedSize, cancel);
                    break;
                }
                case 'V':
                case 'D':
                case 'N':
                case 'A':
                case 'E':
                case 'I':
                case 'J':
                case 'K':
                case 'M':
                case 'X': {
                    skipFully(in, paddedSize, cancel);
                    break;
                }
                default: {
                    // Unknown type: skip payload.
                    skipFully(in, paddedSize, cancel);
                    break;
                }
            }

            totalPayload += paddedSize;
            reportProgress(progress, totalPayload, normalized, lastProgress, false);
            lastProgress = System.currentTimeMillis();
            seenPaths.add(normalized);
        }

        if (!sawEntry && entries == 0) {
            throw new IOException("Archive contains no tar entries (unsupported or corrupt format)");
        }
    }

    private static void reportProgress(Progress progress, long bytes, String path, long last, boolean force) {
        if (progress == null) return;
        long now = System.currentTimeMillis();
        if (!force && now - last < 250) return;
        try {
            progress.onProgress(bytes, path);
        } catch (Throwable ignored) {
        }
    }

    private static int readBlock(InputStream in, byte[] block) throws IOException {
        int total = 0;
        while (total < block.length) {
            int r = in.read(block, total, block.length - total);
            if (r == -1) break;
            total += r;
        }
        return total;
    }

    private static boolean isZeroBlock(byte[] block) {
        for (byte b : block) if (b != 0) return false;
        return true;
    }

    private static void verifyChecksum(byte[] header) throws IOException {
        long recorded = parseNumeric(header, 148, 8);
        if (recorded < 0) throw new IOException("Invalid tar header checksum field");
        long unsignedSum = 0;
        long signedSum = 0;
        for (int i = 0; i < BLOCK; i++) {
            int b = (i >= 148 && i < 156) ? ' ' : (header[i] & 0xff);
            unsignedSum += b;
            signedSum += (i >= 148 && i < 156) ? ' ' : (byte) header[i];
        }
        if (recorded != unsignedSum && recorded != signedSum) {
            throw new IOException("Invalid tar header checksum (expected " + recorded + ", got " + unsignedSum + ")");
        }
    }

    private static String cString(byte[] data, int offset, int length) {
        int end = offset;
        int limit = offset + length;
        while (end < limit && data[end] != 0) end++;
        return new String(data, offset, end - offset, StandardCharsets.UTF_8);
    }

    private static long parseNumeric(byte[] data, int offset, int length) throws IOException {
        if (length <= 0) return 0;
        int first = data[offset] & 0xff;
        if ((first & 0x80) != 0) {
            // GNU base-256 encoding.
            boolean negative = (first & 0x40) != 0;
            long value = negative ? -1 : 0;
            for (int i = 0; i < length; i++) {
                int b = (i == 0) ? (data[offset] & 0x7f) : (data[offset + i] & 0xff);
                value = (value << 8) | b;
            }
            if (negative) throw new IOException("Negative numeric value in tar header");
            return value;
        }
        long value = 0;
        boolean sawDigit = false;
        for (int i = 0; i < length; i++) {
            int b = data[offset + i] & 0xff;
            if (b == 0 || b == ' ') {
                if (sawDigit) break;
                continue;
            }
            if (b < '0' || b > '7') {
                // Tolerate trailing garbage after digits, reject garbage before digits.
                if (sawDigit) break;
                throw new IOException("Invalid octal field in tar header");
            }
            sawDigit = true;
            value = (value << 3) | (b - '0');
            if (value < 0) throw new IOException("Tar numeric field overflow");
        }
        return value;
    }

    private static long padding(long size) {
        long rem = size % BLOCK;
        return rem == 0 ? 0 : BLOCK - rem;
    }

    private static byte[] readData(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int off = 0;
        while (off < length) {
            int r = in.read(data, off, length - off);
            if (r == -1) throw new IOException("Unexpected end of archive");
            off += r;
        }
        return data;
    }

    private static void skipPadding(InputStream in, long size) throws IOException {
        skipFully(in, padding(size), null);
    }

    private static void skipFully(InputStream in, long count, ParallelDownloader.CancelSignal cancel) throws IOException {
        byte[] buffer = null;
        long remaining = count;
        while (remaining > 0) {
            if (cancel != null && cancel.isCancelled()) throw new ParallelDownloader.CancelledException();
            if (buffer == null) buffer = new byte[8192];
            int r = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (r == -1) throw new IOException("Unexpected end of archive while skipping data");
            remaining -= r;
        }
    }

    private static void writeFile(InputStream in, File target, long size, ParallelDownloader.CancelSignal cancel) throws IOException {
        try (OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[65536];
            long remaining = size;
            while (remaining > 0) {
                if (cancel != null && cancel.isCancelled()) throw new ParallelDownloader.CancelledException();
                int r = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (r == -1) throw new IOException("Unexpected end of archive while reading " + target.getName());
                out.write(buffer, 0, r);
                remaining -= r;
            }
        }
        long pad = padding(size);
        if (pad > 0) skipFully(in, pad, cancel);
    }

    private static Map<String, String> parsePax(byte[] data) throws IOException {
        Map<String, String> map = new HashMap<>();
        int pos = 0;
        while (pos < data.length) {
            int space = -1;
            for (int i = pos; i < Math.min(data.length, pos + 20); i++) {
                if (data[i] == ' ') {
                    space = i;
                    break;
                }
            }
            if (space < 0) break;
            int length;
            try {
                length = Integer.parseInt(new String(data, pos, space - pos, StandardCharsets.US_ASCII));
            } catch (NumberFormatException e) {
                throw new IOException("Invalid PAX record length");
            }
            if (length <= 0 || pos + length > data.length) throw new IOException("Invalid PAX record");
            int lineStart = space + 1;
            int lineEnd = pos + length;
            if (lineEnd > lineStart && data[lineEnd - 1] == '\n') lineEnd--;
            String line = new String(data, lineStart, lineEnd - lineStart, StandardCharsets.UTF_8);
            int eq = line.indexOf('=');
            if (eq > 0) {
                map.put(line.substring(0, eq), line.substring(eq + 1));
            }
            pos += length;
        }
        return map;
    }

    /** Normalizes an archive path into safe components; returns null if impossible or unsafe. */
    static List<String> normalizeArchivePath(String path) {
        if (path == null) return null;
        if (path.indexOf('\0') >= 0) return null;
        String p = path.replace('\\', '/');
        while (p.startsWith("/")) p = p.substring(1);
        List<String> parts = new ArrayList<>();
        for (String seg : p.split("/")) {
            if (seg.isEmpty() || ".".equals(seg)) continue;
            if ("..".equals(seg)) {
                if (!parts.isEmpty()) parts.remove(parts.size() - 1);
                else return null; // attempts to escape root
                continue;
            }
            if (seg.length() > 255) return null;
            parts.add(seg);
        }
        if (join(parts).length() > 4096) return null;
        return parts;
    }

    private static String join(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    /**
     * Resolves a directory path inside root using guest-style symlink semantics. Absolute symlink
     * targets are interpreted relative to the rootfs root, never Android's host "/".
     */
    private static File resolveDirectory(File root, String relative, boolean create) throws IOException {
        if (relative == null || relative.isEmpty()) return root;
        List<String> parts = normalizeArchivePath(relative);
        if (parts == null) throw new IOException("Unsafe path: " + relative);
        return resolveComponents(root, parts, create);
    }

    private static File resolveEntryPath(File root, String relative) throws IOException {
        List<String> parts = normalizeArchivePath(relative);
        if (parts == null || parts.isEmpty()) throw new IOException("Unsafe path: " + relative);
        String parentRel = parts.size() > 1 ? join(parts.subList(0, parts.size() - 1)) : "";
        File parent = resolveComponents(root, normalizeArchivePath(parentRel), false);
        return new File(parent, parts.get(parts.size() - 1));
    }

    /**
     * Walks path components from root, expanding existing symlinks as the guest would (absolute
     * targets are rooted at rootfs). The returned File is guaranteed to be within root.
     */
    private static File resolveComponents(File root, List<String> initialParts, boolean createDirs) throws IOException {
        List<String> pending = new ArrayList<>(initialParts);
        List<String> resolved = new ArrayList<>();
        int expansions = 0;
        while (!pending.isEmpty()) {
            String component = pending.remove(0);
            if (component.isEmpty() || ".".equals(component)) continue;
            if ("..".equals(component)) {
                if (!resolved.isEmpty()) resolved.remove(resolved.size() - 1);
                continue;
            }
            File candidate = new File(buildPath(root, resolved), component);
            if (FileUtilsX.isSymlink(candidate)) {
                if (++expansions > 64) throw new IOException("Too many symlink expansions at " + candidate);
                String target = Files.readSymbolicLink(candidate.toPath()).toString();
                if (target.isEmpty() || target.indexOf('\0') >= 0) throw new IOException("Invalid symlink: " + candidate);
                List<String> targetParts = new ArrayList<>();
                String t = target.replace('\\', '/');
                if (t.startsWith("/")) {
                    // Absolute guest symlink: restart from rootfs root.
                    resolved.clear();
                    while (t.startsWith("/")) t = t.substring(1);
                }
                // Relative targets stay relative to the symlink's parent directory, which is
                // already represented by "resolved" (the symlink component has not been added).
                for (String seg : t.split("/")) {
                    if (!seg.isEmpty() && !".".equals(seg)) targetParts.add(seg);
                }
                // Prepend expanded target before remaining pending components.
                pending.addAll(0, targetParts);
                continue;
            }
            if (candidate.exists()) {
                if (!candidate.isDirectory()) {
                    if (!createDirs) {
                        // A non-directory in the middle of a path: treat as non-existent for links.
                        throw new IOException("Not a directory: " + buildPath(root, resolved) + "/" + component);
                    }
                    // Replace a file with a directory when a later layer does so.
                    removeExisting(candidate);
                    FileUtilsX.mkdirs(candidate);
                }
            } else if (createDirs) {
                FileUtilsX.mkdirs(candidate);
                FileUtilsX.chmod(candidate, 0755);
            } else {
                // For hardlink resolution, remaining path may not exist yet; just build it.
            }
            resolved.add(component);
        }
        return buildPath(root, resolved);
    }

    private static File buildPath(File root, List<String> parts) {
        File f = root;
        for (String p : parts) f = new File(f, p);
        return f;
    }

    private static void prepareTargetForFile(File target) throws IOException {
        if (FileUtilsX.isSymlink(target)) {
            Files.deleteIfExists(target.toPath());
        } else if (target.exists() && target.isDirectory()) {
            FileUtilsX.deleteRecursively(target);
        } else if (target.exists()) {
            target.delete();
        }
    }

    private static void removeExisting(File target) throws IOException {
        if (FileUtilsX.isSymlink(target)) {
            Files.deleteIfExists(target.toPath());
        } else if (target.exists()) {
            FileUtilsX.deleteRecursively(target);
        }
    }

    private static void applyMode(File target, int mode, boolean directory) {
        int normalized = FileUtilsX.normalizeMode(mode, directory);
        try {
            Set<PosixFilePermission> perms = permsFromMode(normalized);
            Files.setPosixFilePermissions(target.toPath(), perms);
        } catch (Throwable t) {
            FileUtilsX.chmod(target, normalized);
        }
    }

    private static Set<PosixFilePermission> permsFromMode(int mode) {
        StringBuilder sb = new StringBuilder(9);
        sb.append((mode & 0400) != 0 ? 'r' : '-');
        sb.append((mode & 0200) != 0 ? 'w' : '-');
        sb.append((mode & 0100) != 0 ? 'x' : '-');
        sb.append((mode & 0040) != 0 ? 'r' : '-');
        sb.append((mode & 0020) != 0 ? 'w' : '-');
        sb.append((mode & 0010) != 0 ? 'x' : '-');
        sb.append((mode & 0004) != 0 ? 'r' : '-');
        sb.append((mode & 0002) != 0 ? 'w' : '-');
        sb.append((mode & 0001) != 0 ? 'x' : '-');
        return PosixFilePermissions.fromString(sb.toString());
    }
}
