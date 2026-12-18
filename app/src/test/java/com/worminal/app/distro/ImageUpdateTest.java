package com.worminal.app.distro;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.*;

public class ImageUpdateTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private void write(File root, String name, String text) throws IOException {
        Path path = root.toPath().resolve(name);
        Files.createDirectories(path.getParent());
        Files.write(path, text.getBytes(StandardCharsets.UTF_8));
    }

    private String read(File root, String name) throws IOException {
        return new String(Files.readAllBytes(root.toPath().resolve(name)), StandardCharsets.UTF_8);
    }

    @Test public void updatesBaseAndPreservesEditsAddedFilesAndDeletions() throws Exception {
        File live = temporary.newFolder("live");
        File fresh = temporary.newFolder("fresh");
        write(live, "usr/bin/tool", "v1");
        write(live, "etc/config", "default");
        write(live, "etc/removed", "old");
        ImageUpdate.record(live, () -> false);
        write(live, "etc/config", "my config");
        write(live, "opt/work/file", "my work");
        write(live, "var/lib/packages/db", "installed packages");
        Files.delete(live.toPath().resolve("etc/removed"));
        write(fresh, "usr/bin/tool", "v2");
        write(fresh, "etc/config", "new default");
        write(fresh, "etc/removed", "new default");
        ImageUpdate.record(fresh, () -> false);
        ImageUpdate.preserve(live, fresh, () -> false);
        assertEquals("v2", read(fresh, "usr/bin/tool"));
        assertEquals("my config", read(fresh, "etc/config"));
        assertEquals("my work", read(fresh, "opt/work/file"));
        assertEquals("installed packages", read(fresh, "var/lib/packages/db"));
        assertFalse(new File(fresh, "etc/removed").exists());
        assertEquals("v1", read(live, "usr/bin/tool"));
    }

    @Test public void retainsOriginalBaselineAcrossRepeatedUpdates() throws Exception {
        File first = temporary.newFolder();
        File second = temporary.newFolder();
        File third = temporary.newFolder();
        write(first, "etc/config", "v1");
        ImageUpdate.record(first, () -> false);
        write(first, "etc/config", "local");
        write(second, "etc/config", "v2");
        ImageUpdate.record(second, () -> false);
        ImageUpdate.preserve(first, second, () -> false);
        write(third, "etc/config", "v3");
        ImageUpdate.record(third, () -> false);
        ImageUpdate.preserve(second, third, () -> false);
        assertEquals("local", read(third, "etc/config"));
    }

    @Test public void legacyInstallKeepsEveryExistingFile() throws Exception {
        File live = temporary.newFolder();
        File fresh = temporary.newFolder();
        write(live, "usr/bin/tool", "installed version");
        write(fresh, "usr/bin/tool", "image version");
        write(fresh, "usr/bin/new-tool", "new");
        ImageUpdate.record(fresh, () -> false);
        ImageUpdate.preserve(live, fresh, () -> false);
        assertEquals("installed version", read(fresh, "usr/bin/tool"));
        assertEquals("new", read(fresh, "usr/bin/new-tool"));
    }

    @Test public void handlesDirectorySymlinkConflictsWithoutFollowingHostLinks() throws Exception {
        File live = temporary.newFolder();
        File fresh = temporary.newFolder();
        File outside = temporary.newFolder();
        write(live, "opt/work/file", "base");
        ImageUpdate.record(live, () -> false);
        write(live, "opt/work/file", "local");
        write(outside, "file", "outside");
        Files.createDirectories(fresh.toPath().resolve("opt"));
        Files.createSymbolicLink(fresh.toPath().resolve("opt/work"), outside.toPath());
        ImageUpdate.record(fresh, () -> false);
        ImageUpdate.preserve(live, fresh, () -> false);
        assertEquals("local", read(fresh, "opt/work/file"));
        assertEquals("outside", read(outside, "file"));
        Files.createSymbolicLink(live.toPath().resolve("broken"), Paths.get("/missing"));
        ImageUpdate.preserve(live, fresh, () -> false);
        assertEquals(Paths.get("/missing"), Files.readSymbolicLink(fresh.toPath().resolve("broken")));
    }

    @Test public void cancellationLeavesLiveFilesystemUntouched() throws Exception {
        File live = temporary.newFolder();
        File fresh = temporary.newFolder();
        write(live, "data", "keep me");
        assertThrows(IOException.class, () -> ImageUpdate.preserve(live, fresh, () -> true));
        assertEquals("keep me", read(live, "data"));
    }

    @Test public void corruptBaselineFailsWithoutReplacingLiveFiles() throws Exception {
        File live = temporary.newFolder();
        File fresh = temporary.newFolder();
        write(live, "data", "keep me");
        write(live, ".worminal-image.json", "{\"version\":1,\"files\":{\"../escape\":\"bad\"}}");
        assertThrows(IOException.class, () -> ImageUpdate.preserve(live, fresh, () -> false));
        assertEquals("keep me", read(live, "data"));
    }

    @Test public void commitRetainsRestorableFilesystem() throws Exception {
        File live = temporary.newFolder("live");
        File fresh = temporary.newFolder("fresh");
        write(live, "data", "before");
        write(fresh, "data", "after");
        ImageUpdate.commit(fresh, live, true);
        assertEquals("after", read(live, "data"));
        assertEquals("before", read(ImageUpdate.previous(live), "data"));
        ImageUpdate.restore(live);
        assertEquals("before", read(live, "data"));
        assertEquals("after", read(ImageUpdate.previous(live), "data"));
        ImageUpdate.restore(live);
        assertEquals("after", read(live, "data"));
    }

    @Test public void commitFailureAndInterruptedCommitRecoverOriginal() throws Exception {
        File live = temporary.newFolder("live");
        write(live, "data", "before");
        File missing = new File(temporary.getRoot(), "missing");
        assertThrows(IOException.class, () -> ImageUpdate.commit(missing, live, true));
        assertEquals("before", read(live, "data"));
        Files.move(live.toPath(), ImageUpdate.previous(live).toPath());
        ImageUpdate.recover(live);
        assertEquals("before", read(live, "data"));
    }
}
