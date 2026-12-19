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
            /* Reject incomplete asset sets before replacing the installed runtime. */
            for (String rel : FILES) {
                String assetPath = base + "/" + rel;
                try (InputStream probe = assets.open(assetPath)) {
                } catch (IOException e) {
                    throw new IOException("Worminal is missing a required file: " + assetPath + ". Reinstall the app.", e);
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
        GuestShell shell = GuestShell.find(rootfs);
        String guestShell = shell.path;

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
        FileUtilsX.chmod(tmp, 01777);
        FileUtilsX.chmod(shm, 01777);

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
        addMissingDevBinds(argList);
        argList.add("--bind=" + home.getAbsolutePath() + ":/root");
        argList.add("--bind=" + tmp.getAbsolutePath() + ":/tmp");
        argList.add("--bind=" + shm.getAbsolutePath() + ":/dev/shm");
        argList.add(l2sBindArgument(l2s));
        argList.addAll(shell.arguments);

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

    /* Android does not guarantee /dev/fd or standard stream links. */
    private static void addMissingDevBinds(java.util.List<String> args) {
        if (!new File("/dev/fd").exists()) {
            args.add("--bind=/proc/self/fd:/dev/fd");
        }
        String[] names = {"stdin", "stdout", "stderr"};
        for (int i = 0; i < names.length; i++) {
            File devLink = new File("/dev", names[i]);
            File procFd = new File("/proc/self/fd/" + i);
            if (!devLink.exists() && procFd.exists()) {
                args.add("--bind=" + procFd.getAbsolutePath() + ":/dev/" + names[i]);
            }
        }
    }

    /* L2S links store host paths, so bind the store at the same guest path. */
    static String l2sBindArgument(File l2s) {
        String path = l2s.getAbsolutePath();
        return "--bind=" + path + ":" + path + "!";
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
