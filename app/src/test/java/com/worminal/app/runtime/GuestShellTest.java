package com.worminal.app.runtime;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.Assert.*;

public class GuestShellTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private void executable(File root, String name) throws IOException {
        Path file = root.toPath().resolve(name);
        Files.createDirectories(file.getParent());
        Files.write(file, new byte[]{1, 2, 3});
        assertTrue(file.toFile().setExecutable(true));
    }

    @Test public void resolvesWolfiAbsoluteBusyboxLink() throws Exception {
        File root = temporary.newFolder();
        executable(root, "bin/busybox");
        Files.createSymbolicLink(root.toPath().resolve("bin/sh"), java.nio.file.Paths.get("/bin/busybox"));
        GuestShell shell = GuestShell.find(root);
        assertEquals("/bin/sh", shell.path);
        assertEquals(Arrays.asList("/bin/sh", "-l"), shell.arguments);
    }

    @Test public void resolvesMergedUsrAndRelativeLinks() throws Exception {
        File root = temporary.newFolder();
        executable(root, "usr/bin/dash");
        Files.createSymbolicLink(root.toPath().resolve("bin"), java.nio.file.Paths.get("/usr/bin"));
        Files.createSymbolicLink(root.toPath().resolve("usr/bin/sh"), java.nio.file.Paths.get("dash"));
        assertEquals("/bin/sh", GuestShell.find(root).path);
    }

    @Test public void honorsRootShellInPasswd() throws Exception {
        File root = temporary.newFolder();
        executable(root, "usr/local/bin/fish");
        executable(root, "bin/bash");
        Files.createDirectories(root.toPath().resolve("etc"));
        Files.write(root.toPath().resolve("etc/passwd"),
            "root:x:0:0:root:/root:/usr/local/bin/fish\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("/usr/local/bin/fish", GuestShell.find(root).path);
    }

    @Test public void fallsBackWhenPasswdHasNologin() throws Exception {
        File root = temporary.newFolder();
        executable(root, "bin/ash");
        executable(root, "sbin/nologin");
        Files.createDirectories(root.toPath().resolve("etc"));
        Files.write(root.toPath().resolve("etc/passwd"),
            "root:x:0:0:root:/root:/sbin/nologin\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("/bin/ash", GuestShell.find(root).path);
    }

    @Test public void findsCustomShellFromEtcShells() throws Exception {
        File root = temporary.newFolder();
        executable(root, "opt/shells/zsh");
        Files.createDirectories(root.toPath().resolve("etc"));
        Files.write(root.toPath().resolve("etc/shells"),
            "# available shells\n/opt/shells/zsh\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("/opt/shells/zsh", GuestShell.find(root).path);
    }

    @Test public void invokesBusyboxAppletWhenShLinkIsMissing() throws Exception {
        File root = temporary.newFolder();
        executable(root, "usr/bin/busybox");
        assertEquals(Arrays.asList("/usr/bin/busybox", "sh", "-l"), GuestShell.find(root).arguments);
    }

    @Test public void supportsCommonAlternativeShells() throws Exception {
        for (String name : new String[]{"ash", "dash", "zsh", "ksh", "mksh", "yash", "fish", "tcsh", "csh", "nu", "elvish"}) {
            File root = temporary.newFolder();
            executable(root, "usr/bin/" + name);
            GuestShell shell = GuestShell.find(root);
            assertEquals("/usr/bin/" + name, shell.path);
            if (name.equals("nu")) assertEquals("--login", shell.arguments.get(1));
            if (name.equals("elvish")) assertEquals(1, shell.arguments.size());
        }
    }

    @Test public void ignoresHostPathsBrokenLinksAndLinkCycles() throws Exception {
        File root = temporary.newFolder();
        Files.createDirectories(root.toPath().resolve("bin"));
        Files.createSymbolicLink(root.toPath().resolve("bin/bash"), java.nio.file.Paths.get("/bin/sh"));
        Files.createSymbolicLink(root.toPath().resolve("bin/sh"), java.nio.file.Paths.get("/bin/bash"));
        assertThrows(IOException.class, () -> GuestShell.find(root));
        Files.delete(root.toPath().resolve("bin/bash"));
        Files.delete(root.toPath().resolve("bin/sh"));
        Files.createSymbolicLink(root.toPath().resolve("bin/sh"), java.nio.file.Paths.get("../../../../bin/bash"));
        assertThrows(IOException.class, () -> GuestShell.find(root));
    }

    @Test public void rejectsNonExecutableFilesAndShelllessImage() throws Exception {
        File root = temporary.newFolder();
        executable(root, "bin/bash");
        assertTrue(new File(root, "bin/bash").setExecutable(false, false));
        assertThrows(IOException.class, () -> GuestShell.find(root));
    }
}
