package com.worminal.app.runtime;

import android.content.Context;
import android.content.res.AssetManager;

import com.worminal.app.distro.DistroManager;
import com.worminal.app.util.FileUtilsX;
import com.worminal.app.util.WorminalDirs;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Installs Termux proot + loader bits from APK assets and builds proot command lines. */
public final class ProotRuntime {

    private static final String BOOTSTRAP_VERSION = "worminal-termux-proot-v1";

    private static final String[] FILES = {
        "bin/proot",
        "lib/libtalloc.so.2",
        "lib/libandroid-shmem.so",
        "libexec/proot/loader",
        "libexec/proot/loader32"
    };

    public static final class SessionSpec {
        public final String shellPath;
        public final String cwd;
        public final String[] args;
        public final String[] env;
        public final String guestShell;

        SessionSpec(String shellPath, String cwd, String[] args, String[] env, String guestShell) {
            this.shellPath = shellPath;
            this.cwd = cwd;
            this.args = args;
            this.env = env;
            this.guestShell = guestShell;
        }
    }

    private ProotRuntime() {}

    public static synchronized void ensureBootstrap(Context context) throws IOException {
        WorminalDirs.ensureBaseDirs(context);
        String abi = WorminalDirs.currentAbi();
        if (!WorminalDirs.isKnownAbi(abi)) {
            throw new IOException("Unsupported device ABI: " + abi);
        }
        File prefix = WorminalDirs.prefix(context);
        File marker = new File(prefix, ".bootstrap");
        String wanted = BOOTSTRAP_VERSION + "|" + abi;
        boolean upToDate = marker.isFile() && wanted.equals(readSmallFile(marker));
        if (upToDate) {
            for (String rel : FILES) {
                if (!new File(prefix, rel).isFile()) {
                    upToDate = false;
                    break;
                }
            }
        }
        if (!upToDate) {
            FileUtilsX.mkdirs(prefix);
            AssetManager assets = context.getAssets();
            String base = "termux/" + abi;
            // Verify that the asset set exists before copying anything.
            for (String rel : FILES) {
                String assetPath = base + "/" + rel;
                try (InputStream probe = assets.open(assetPath)) {
                    // Just checking availability; opened again during copy.
                } catch (IOException e) {
                    throw new IOException("Missing runtime asset: " + assetPath + " (rebuild with scripts/fetch_termux_libs.sh)", e);
                }
            }
            for (String rel : FILES) {
                File dest = new File(prefix, rel);
                File parent = dest.getParentFile();
                if (parent != null) FileUtilsX.mkdirs(parent);
                File temp = new File(parent, dest.getName() + ".tmp");
                try (InputStream in = assets.open(base + "/" + rel);
                     OutputStream out = new FileOutputStream(temp)) {
                    FileUtilsX.copyStream(in, out);
                }
                if (dest.exists()) dest.delete();
                if (!temp.renameTo(dest)) {
                    FileUtilsX.copyFile(temp, dest);
                    temp.delete();
                }
            }
            applyPermissions(context);
            try (OutputStream out = new FileOutputStream(marker)) {
                out.write(wanted.getBytes(StandardCharsets.UTF_8));
            }
        } else {
            applyPermissions(context);
        }
        FileUtilsX.mkdirs(WorminalDirs.prootTmp(context));
        FileUtilsX.mkdirs(new File(prefix, "l2s"));
    }

    private static void applyPermissions(Context context) {
        FileUtilsX.makeExecutable(WorminalDirs.prootBin(context));
        FileUtilsX.makeExecutable(WorminalDirs.prootLoader(context));
        FileUtilsX.makeExecutable(WorminalDirs.prootLoader32(context));
        File libDir = WorminalDirs.prootLibDir(context);
        File[] libs = libDir.listFiles();
        if (libs != null) {
            for (File lib : libs) {
                if (lib.isFile()) FileUtilsX.chmod(lib, 0644);
            }
        }
    }

    public static SessionSpec buildSession(Context context, DistroManager.Distro distro) throws IOException {
        ensureBootstrap(context);
        File rootfs = WorminalDirs.rootfs(context, distro.id);
        if (!rootfs.isDirectory()) {
            throw new IOException("Root filesystem is missing for " + distro.name);
        }
        String guestShell = findGuestShell(rootfs);
        if (guestShell == null) {
            throw new IOException("No /bin/sh or /bin/bash found in " + distro.name);
        }

        File prefix = WorminalDirs.prefix(context);
        File proot = WorminalDirs.prootBin(context);
        File loader = WorminalDirs.prootLoader(context);
        File loader32 = WorminalDirs.prootLoader32(context);
        File libDir = WorminalDirs.prootLibDir(context);
        File prootTmp = WorminalDirs.prootTmp(context);
        File l2s = new File(prefix, "l2s");
        FileUtilsX.mkdirs(l2s);

        File home = WorminalDirs.home(context);
        File tmp = WorminalDirs.sharedTmp(context);
        File shm = WorminalDirs.sharedShm(context);
        FileUtilsX.mkdirs(home);
        FileUtilsX.mkdirs(tmp);
        FileUtilsX.mkdirs(shm);
        FileUtilsX.mkdirs(prootTmp);

        String prootPath = proot.getAbsolutePath();
        java.util.List<String> argList = new java.util.ArrayList<>();
        argList.add(prootPath);
        argList.add("--kill-on-exit");
        argList.add("--link2symlink");
        argList.add("--sysvipc");
        argList.add("-L");
        argList.add("--change-id=0:0");
        argList.add("--rootfs=" + rootfs.getAbsolutePath());
        argList.add("--cwd=/root");
        argList.add("--bind=/dev");
        argList.add("--bind=/proc");
        argList.add("--bind=/sys");
        argList.add("--bind=/dev/urandom:/dev/random");
        argList.add("--bind=" + home.getAbsolutePath() + ":/root");
        argList.add("--bind=" + tmp.getAbsolutePath() + ":/tmp");
        argList.add("--bind=" + shm.getAbsolutePath() + ":/dev/shm");
        argList.add(guestShell);
        argList.add("-l");

        java.util.List<String> envList = new java.util.ArrayList<>();
        envList.add("LD_LIBRARY_PATH=" + libDir.getAbsolutePath());
        envList.add("PROOT_LOADER=" + loader.getAbsolutePath());
        envList.add("PROOT_LOADER_32=" + loader32.getAbsolutePath());
        envList.add("PROOT_TMP_DIR=" + prootTmp.getAbsolutePath());
        envList.add("PROOT_L2S_DIR=" + l2s.getAbsolutePath());
        envList.add("HOME=/root");
        envList.add("USER=root");
        envList.add("LOGNAME=root");
        envList.add("SHELL=" + guestShell);
        envList.add("TERM=xterm-256color");
        envList.add("COLORTERM=truecolor");
        envList.add("LANG=C.UTF-8");
        envList.add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        envList.add("PWD=/root");
        envList.add("TMPDIR=/tmp");

        return new SessionSpec(prootPath, home.getAbsolutePath(),
            argList.toArray(new String[0]), envList.toArray(new String[0]), guestShell);
    }

    private static String findGuestShell(File rootfs) {
        String[] candidates = {"/bin/bash", "/usr/bin/bash", "/bin/sh", "/usr/bin/sh"};
        for (String c : candidates) {
            File f = new File(rootfs, c.substring(1));
            if (f.isFile()) return c;
        }
        return null;
    }

    private static String readSmallFile(File file) {
        try (InputStream in = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[256];
            int n = in.read(buf);
            if (n <= 0) return "";
            return new String(buf, 0, n, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }
}
