package com.worminal.app.runtime;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class GuestShell {
    private static final List<String> NAMES = Arrays.asList(
        "bash", "sh", "ash", "dash", "zsh", "ksh", "mksh", "yash", "fish", "tcsh", "csh", "nu", "elvish");
    public final String path;
    public final List<String> arguments;

    private GuestShell(String path, List<String> arguments) {
        this.path = path;
        this.arguments = arguments;
    }

    public static GuestShell find(File root) throws IOException {
        Set<String> candidates = new LinkedHashSet<>();
        readShells(root, "/etc/passwd", true, candidates);
        for (String name : NAMES) {
            for (String dir : new String[]{"/bin/", "/usr/bin/", "/usr/local/bin/"}) candidates.add(dir + name);
        }
        readShells(root, "/etc/shells", false, candidates);
        for (String candidate : candidates) {
            String name = candidate.substring(candidate.lastIndexOf('/') + 1);
            if (!NAMES.contains(name) || !executable(root, candidate)) continue;
            List<String> args = new ArrayList<>();
            args.add(candidate);
            /* csh rejects -l combined with other flags; nu uses --login. */
            if ("nu".equals(name)) args.add("--login");
            else if (!"elvish".equals(name)) args.add("-l");
            return new GuestShell(candidate, args);
        }
        for (String candidate : new String[]{"/bin/busybox", "/usr/bin/busybox", "/busybox/sh", "/busybox/busybox"}) {
            if (executable(root, candidate)) {
                return new GuestShell(candidate, candidate.endsWith("/sh")
                    ? Arrays.asList(candidate, "-l") : Arrays.asList(candidate, "sh", "-l"));
            }
        }
        throw new IOException("This image has no supported shell. Use an image with sh, bash, ash, dash, zsh, ksh, fish or BusyBox.");
    }

    private static boolean executable(File root, String guest) {
        try {
            Path path = resolve(root, guest);
            return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.isExecutable(path);
        } catch (IOException e) {
            return false;
        }
    }

    private static void readShells(File root, String guest, boolean passwd, Set<String> candidates) {
        try (BufferedReader reader = Files.newBufferedReader(resolve(root, guest), StandardCharsets.UTF_8)) {
            String line;
            int count = 0;
            while ((line = reader.readLine()) != null && count++ < 4096) {
                if (passwd) {
                    String[] fields = line.split(":", -1);
                    if (fields.length >= 7 && "0".equals(fields[2])) candidates.add(fields[6]);
                } else {
                    String value = line.split("#", 2)[0].trim();
                    if (value.startsWith("/")) candidates.add(value);
                }
            }
        } catch (IOException ignored) {
        }
    }

    /* Absolute links restart at the guest root, including links in parent directories. */
    static Path resolve(File root, String guest) throws IOException {
        Path base = root.toPath().toAbsolutePath().normalize();
        Path current = base;
        Deque<String> pending = new ArrayDeque<>(Arrays.asList(guest.split("/")));
        int links = 0;
        while (!pending.isEmpty()) {
            String part = pending.removeFirst();
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) {
                if (!current.equals(base)) current = current.getParent();
                continue;
            }
            Path next = current.resolve(part);
            if (Files.isSymbolicLink(next)) {
                if (++links > 40) throw new IOException("Too many shell symlinks");
                String target = Files.readSymbolicLink(next).toString();
                if (target.startsWith("/")) current = base;
                String[] parts = target.split("/");
                for (int i = parts.length - 1; i >= 0; i--) pending.addFirst(parts[i]);
            } else {
                current = next;
            }
        }
        return current;
    }
}
